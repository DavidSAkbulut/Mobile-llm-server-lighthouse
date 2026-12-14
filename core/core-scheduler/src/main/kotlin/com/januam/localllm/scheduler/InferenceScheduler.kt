package com.januam.localllm.scheduler

import com.januam.localllm.inference.GenerationEvent
import com.januam.localllm.inference.GenerationRequest
import kotlinx.coroutines.flow.Flow

interface InferenceScheduler {

    fun schedule(request: GenerationRequest): Flow<GenerationEvent>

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
