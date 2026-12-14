package io.github.davidsakbulut.lighthouse.scheduler

import io.github.davidsakbulut.lighthouse.inference.GenerationEvent
import io.github.davidsakbulut.lighthouse.inference.GenerationRequest
import io.github.davidsakbulut.lighthouse.inference.InferenceEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Semaphore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * FIFO-ish admission control in front of the engines: at most [SchedulerPolicy.maxConcurrent]
 * generations run at once, at most [SchedulerPolicy.queueCapacity] wait, the rest are rejected.
 */
class DefaultInferenceScheduler(
    private val resolveEngine: suspend (modelId: String) -> InferenceEngine?,
    private val policy: SchedulerPolicy = SchedulerPolicy(),
) : InferenceScheduler {

    private val permits = Semaphore(policy.maxConcurrent)
    private val waiting = AtomicInteger(0)
    private val active = ConcurrentHashMap<String, InferenceEngine>()

    override fun schedule(request: GenerationRequest): Flow<GenerationEvent> = flow {
        if (waiting.incrementAndGet() > policy.queueCapacity) {
            waiting.decrementAndGet()
            emit(GenerationEvent.Failed("queue_full", "Server is busy, try again shortly"))
            return@flow
        }
        try {
            permits.acquire()
        } finally {
            waiting.decrementAndGet()
        }

        try {
            val engine = resolveEngine(request.modelId)
            if (engine == null) {
                emit(GenerationEvent.Failed("model_not_loaded", "Model ${request.modelId} is not loaded"))
                return@flow
            }
            active[request.requestId] = engine
            emitAll(engine.generate(request))
        } finally {
            active.remove(request.requestId)
            permits.release()
        }
    }

    override suspend fun cancel(requestId: String) {
        active[requestId]?.cancel(requestId)
    }

    override suspend fun getQueueSize(): Int = waiting.get()

    override suspend fun getActiveRequests(): List<String> = active.keys.toList()
}
