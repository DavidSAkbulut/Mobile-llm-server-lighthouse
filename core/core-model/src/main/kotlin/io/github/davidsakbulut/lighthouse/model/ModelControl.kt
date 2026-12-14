package io.github.davidsakbulut.lighthouse.model

/** Loading and unloading installed models; implemented by the platform (the Android app). */
interface ModelControl {
    /** Loads [id] into its engine, replacing whatever was loaded. Slow: seconds for large models. */
    suspend fun load(id: String): Result<Unit>

    suspend fun unload(id: String): Result<Unit>
}

class ModelNotFoundException(id: String) : Exception("Model $id is not installed")
