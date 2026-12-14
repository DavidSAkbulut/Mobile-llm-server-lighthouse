package io.github.davidsakbulut.lighthouse.model

interface ModelRepository {

    suspend fun listModels(): List<ModelDescriptor>

    suspend fun getModel(id: String): ModelDescriptor?
}
