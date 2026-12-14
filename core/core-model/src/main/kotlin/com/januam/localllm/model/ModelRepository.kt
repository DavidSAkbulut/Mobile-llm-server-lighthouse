package com.januam.localllm.model

interface ModelRepository {

    suspend fun listModels(): List<ModelDescriptor>

    suspend fun getModel(id: String): ModelDescriptor?
}
