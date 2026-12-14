package com.januam.localllm.data

import com.januam.localllm.inference.InferenceEngine
import com.januam.localllm.model.ModelDescriptor
import com.januam.localllm.model.ModelFormat
import com.januam.localllm.model.ModelRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Installed models = the *.gguf files in the app's private models folder. */
class FileModelRepository(
    private val dir: File,
    private val engine: InferenceEngine,
) : ModelRepository {

    override suspend fun listModels(): List<ModelDescriptor> {
        val loadedId = engine.getStatus().loadedModelId
        val files = withContext(Dispatchers.IO) {
            dir.listFiles { f -> f.isFile && f.name.endsWith(".gguf", ignoreCase = true) }.orEmpty().sortedBy { it.name }
        }
        return files.map { f ->
            val id = f.nameWithoutExtension
            ModelDescriptor(
                id = id,
                name = id,
                repository = "local",
                filename = f.name,
                format = ModelFormat.GGUF,
                engineId = engine.engineId,
                quantization = QUANT.find(id)?.value?.uppercase(),
                fileSizeBytes = f.length(),
                downloaded = true,
                loaded = id == loadedId,
                apiEnabled = id == loadedId,
            )
        }
    }

    override suspend fun getModel(id: String): ModelDescriptor? = listModels().firstOrNull { it.id == id }

    private companion object {
        val QUANT = Regex("""(?i)(?:IQ|Q)\d(?:_[A-Z0-9]+)*|F16|BF16|F32""")
    }
}
