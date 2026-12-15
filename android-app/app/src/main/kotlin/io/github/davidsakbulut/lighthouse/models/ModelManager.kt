package io.github.davidsakbulut.lighthouse.models

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import android.util.Log
import io.github.davidsakbulut.lighthouse.feature.models.ContextUi
import io.github.davidsakbulut.lighthouse.feature.models.DraftUi
import io.github.davidsakbulut.lighthouse.feature.models.GpuUi
import io.github.davidsakbulut.lighthouse.feature.models.HubFile
import io.github.davidsakbulut.lighthouse.feature.models.HubUi
import io.github.davidsakbulut.lighthouse.feature.models.ModelItem
import io.github.davidsakbulut.lighthouse.feature.models.ModelsActions
import io.github.davidsakbulut.lighthouse.feature.models.ModelsUiState
import io.github.davidsakbulut.lighthouse.inference.Accelerator
import io.github.davidsakbulut.lighthouse.inference.InferenceEngine
import io.github.davidsakbulut.lighthouse.inference.LayerSplit
import io.github.davidsakbulut.lighthouse.inference.ModelLoadConfig
import io.github.davidsakbulut.lighthouse.inference.ModelLoadResult
import io.github.davidsakbulut.lighthouse.model.ModelControl
import io.github.davidsakbulut.lighthouse.model.ModelDescriptor
import io.github.davidsakbulut.lighthouse.model.ModelFormat
import io.github.davidsakbulut.lighthouse.model.ModelNotFoundException
import io.github.davidsakbulut.lighthouse.model.ModelRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * Owns the GGUF files in [modelsDir]: download (resumable), import, load into the engine,
 * unload, delete. Also the server's view of the models ([ModelRepository]) and its admin
 * load/unload hook ([ModelControl]).
 */
class ModelManager(
    private val context: Context,
    private val modelsDir: File,
    private val engine: InferenceEngine,
    private val scope: CoroutineScope,
) : ModelRepository, ModelControl, ModelsActions {

    private data class Transfer(val id: String, val name: String, val done: Long, val total: Long)

    private val prefs = context.getSharedPreferences("models", Context.MODE_PRIVATE)
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val files = MutableStateFlow(scanFiles())
    private val transfers = MutableStateFlow<Map<String, Transfer>>(emptyMap())
    private val loadingId = MutableStateFlow<String?>(null)
    private val loadedId = MutableStateFlow<String?>(null)
    private val message = MutableStateFlow<String?>(null)
    private val gpu = MutableStateFlow(GpuUi(enabled = prefs.getBoolean(KEY_GPU, true)))
    private val draft = MutableStateFlow(DraftUi(enabled = prefs.getBoolean(KEY_DRAFT, true)))
    @Volatile private var gpuDevices: List<Accelerator> = emptyList()
    private val gpuProbe = CompletableDeferred<Unit>()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val userCancelled = ConcurrentHashMap.newKeySet<String>()
    private val loadMutex = Mutex()

    /**
     * Automatic context window: as much as RAM permits, since agents such as OpenCode send long
     * system prompts. The KV cache is only allocated per request, as needed, and the native side
     * also caps it at the model's own limit.
     */
    private val totalRam: Long = ActivityManager.MemoryInfo().also {
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(it)
    }.totalMem

    private val autoContext: Int = run {
        val mem = totalRam
        when {
            mem >= 7_500_000_000L -> 32_768
            mem >= 5_500_000_000L -> 16_384
            else -> 8_192
        }
    }

    private val hubClient = HuggingFaceHub(http)
    private val hub = MutableStateFlow(HubUi())
    private var hubSearchJob: Job? = null
    private var hubFilesJob: Job? = null

    private val ctx = MutableStateFlow(ContextUi(setting = prefs.getInt(KEY_CONTEXT, 0), autoTokens = autoContext))

    /** What the user chose (or automatic); the engine caps it at the model's limit. */
    private val contextLength: Int get() = ctx.value.chosen

    val state: StateFlow<ModelsUiState> =
        combine(files, transfers, loadingId, loadedId, message) { files, transfers, loading, loaded, msg ->
            buildState(files, transfers, loading, loaded, msg)
        }.combine(gpu) { s, g -> s.copy(gpu = g) }
            .combine(ctx) { s, c -> s.copy(context = c) }
            .combine(draft) { s, d -> s.copy(draft = d) }
            .combine(hub) { s, h -> s.copy(hub = h.copy(files = h.files.map { f -> withStatus(f, s) })) }
            .stateIn(scope, SharingStarted.Eagerly, ModelsUiState())

    init {
        // A GPU load that never finished means the GPU driver crashed the app (a native crash
        // cannot be caught). Stay on the CPU from now on instead of crashing again.
        if (prefs.getBoolean(KEY_GPU_LOAD_PENDING, false)) {
            prefs.edit().putBoolean(KEY_GPU_LOAD_PENDING, false).putBoolean(KEY_GPU, false).commit()
            gpu.update { it.copy(enabled = false) }
            message.value = "The GPU crashed the app while loading a model, so GPU acceleration is now off. Models run on the CPU."
        }
        // Probing Vulkan loads the native library and can take a moment; keep it off the main thread.
        scope.launch(Dispatchers.IO) {
            gpuDevices = runCatching { engine.accelerators() }.getOrDefault(emptyList())
            val experimental = gpuDevices.isNotEmpty() && gpuDevices.all { it.experimental }
            gpu.update { g ->
                g.copy(
                    checked = true,
                    devices = gpuDevices.map { a -> if (a.memoryBytes > 0) "${a.name} · ${gb(a.memoryBytes)}" else a.name },
                    experimental = experimental,
                    // An experimental GPU stays off until the user turns it on themselves.
                    enabled = if (prefs.contains(KEY_GPU)) g.enabled else !experimental,
                )
            }
            gpuProbe.complete(Unit)
        }
    }

    // ---- ModelsActions (UI) -------------------------------------------------------------

    override fun requestDownload(id: String) {
        val entry = ModelCatalog.byId(id) ?: return
        startDownload(entry.id, entry.name, entry.url, entry.fileName, entry.sizeBytes)
    }

    override fun requestDownloadUrl(url: String) {
        val link = url.trim().replace("/blob/", "/resolve/")
        val fileName = link.substringBefore('?').substringAfterLast('/').let { URLDecoder.decode(it, "UTF-8") }
        when {
            !link.startsWith("https://") -> message.value = "Use an https:// link to a .gguf file."
            !fileName.endsWith(".gguf", ignoreCase = true) -> message.value = "The link must point to a .gguf file."
            else -> {
                val id = fileName.substringBeforeLast('.')
                startDownload(id, id, link, fileName, expectedBytes = -1)
            }
        }
    }

    override fun cancelDownload(id: String) {
        userCancelled += id
        jobs[id]?.cancel()
    }

    override fun requestLoad(id: String) {
        scope.launch { doLoad(id).onFailure { message.value = it.message } }
    }

    override fun requestUnload(id: String) {
        scope.launch { unloadModel(id).onFailure { message.value = it.message } }
    }

    override fun requestDelete(id: String) {
        scope.launch {
            if (loadedId.value == id) unloadModel(id)
            withContext(Dispatchers.IO) { fileFor(id)?.delete() }
            if (prefs.getString(KEY_LAST_LOADED, null) == id) prefs.edit().remove(KEY_LAST_LOADED).apply()
            refreshFiles()
        }
    }

    override fun setContextLength(tokens: Int) {
        if (tokens != 0 && tokens !in ContextUi.MIN..ContextUi.MAX) {
            message.value = "Enter a context window between ${ContextUi.MIN} and ${ContextUi.MAX} tokens."
            return
        }
        prefs.edit().putInt(KEY_CONTEXT, tokens).apply()
        ctx.update { it.copy(setting = tokens) }
        engine.setContextLength(ctx.value.chosen)
    }

    override fun setGpuEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_GPU, enabled).apply()
        gpu.update { it.copy(enabled = enabled) }
        val loaded = loadedId.value ?: return
        // Offloading is decided at load time, so reload the current model with the new setting.
        scope.launch { doLoad(loaded, force = true).onFailure { message.value = it.message } }
    }

    override fun setDraftEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DRAFT, enabled).apply()
        draft.update { it.copy(enabled = enabled) }
        val loaded = loadedId.value ?: return
        // The draft is loaded beside the model, so reload it with the new setting.
        scope.launch { doLoad(loaded, force = true).onFailure { message.value = it.message } }
    }

    override fun dismissMessage() {
        message.value = null
    }

    /** Copies a user-picked .gguf (Storage Access Framework) into the models folder. */
    override fun searchHub(query: String) {
        val q = query.trim()
        if (q.length < 2) {
            hub.update { it.copy(query = q, error = "Type at least 2 letters.") }
            return
        }
        hubSearchJob?.cancel()
        hubFilesJob?.cancel()
        hub.update { HubUi(query = q, searching = true, results = it.results) }
        hubSearchJob = scope.launch(Dispatchers.IO) {
            try {
                val results = hubClient.search(q)
                hub.update { it.copy(searching = false, results = results, error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Hugging Face search failed", e)
                hub.update { it.copy(searching = false, error = hubError(e)) }
            }
        }
    }

    override fun openHubRepo(repo: String?) {
        hubFilesJob?.cancel()
        if (repo == null || !HuggingFaceHub.REPO.matches(repo)) {
            hub.update { it.copy(openRepo = null, files = emptyList(), loadingFiles = false) }
            return
        }
        hub.update { it.copy(openRepo = repo, files = emptyList(), loadingFiles = true, error = null) }
        hubFilesJob = scope.launch(Dispatchers.IO) {
            try {
                val result = hubClient.files(repo, totalRam)
                val error = when {
                    result.gated -> "This model needs a Hugging Face account and an accepted licence. Lighthouse downloads without an account, so pick another repository."
                    result.files.isEmpty() -> "No single-file GGUF model in this repository."
                    else -> null
                }
                hub.update {
                    if (it.openRepo != repo) it
                    else it.copy(loadingFiles = false, files = if (result.gated) emptyList() else result.files, error = error)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Hugging Face file list failed", e)
                hub.update { if (it.openRepo != repo) it else it.copy(loadingFiles = false, error = hubError(e)) }
            }
        }
    }

    override fun downloadHubFile(repo: String, file: HubFile) {
        val fileName = file.name
        if (!HuggingFaceHub.REPO.matches(repo) || !fileName.endsWith(".gguf", ignoreCase = true) || fileName.startsWith(".")) {
            message.value = "Cannot download $fileName."
            return
        }
        val id = fileName.substringBeforeLast('.')
        startDownload(id, id, HuggingFaceHub.fileUrl(repo, file.path), fileName, file.sizeBytes)
    }

    /** A hub file's state on this phone: installed, downloading, or not here yet. */
    private fun withStatus(file: HubFile, state: ModelsUiState): HubFile {
        val id = file.name.substringBeforeLast('.')
        val local = state.onDevice.firstOrNull { it.id == id } ?: state.catalog.firstOrNull { it.id == id && it.status == ModelItem.Status.Downloading }
        return when (local?.status) {
            null, ModelItem.Status.Available -> file
            ModelItem.Status.Downloading -> file.copy(status = ModelItem.Status.Downloading, progress = local.progress)
            else -> file.copy(status = ModelItem.Status.Installed)
        }
    }

    private fun hubError(e: Throwable): String = when (e) {
        is java.net.UnknownHostException -> "No internet connection."
        is java.net.SocketTimeoutException -> "Hugging Face did not answer in time. Try again."
        else -> e.message ?: "Hugging Face could not be reached."
    }

    fun importFrom(uri: Uri) {
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) to c.getLong(1) else null }
        val (fileName, size) = name ?: (uri.lastPathSegment.orEmpty() to -1L)
        if (!fileName.endsWith(".gguf", ignoreCase = true)) {
            message.value = "Pick a .gguf model file."
            return
        }
        val id = fileName.substringBeforeLast('.')
        if (!hasSpaceFor(size)) return
        runTransfer(id, id, fileName, size) { part, onProgress ->
            val input = context.contentResolver.openInputStream(uri) ?: error("Cannot open the file")
            input.use { copy(it, FileOutputStream(part), 0, onProgress) }
        }
    }

    // ---- ModelControl (server admin API) ------------------------------------------------

    override suspend fun load(id: String): Result<Unit> = doLoad(id)

    override suspend fun unload(id: String): Result<Unit> = unloadModel(id)

    // ---- ModelRepository (server /v1/models, /admin/v1/models) ---------------------------

    override suspend fun listModels(): List<ModelDescriptor> {
        val loaded = loadedId.value
        return files.value.map { f ->
            val id = f.nameWithoutExtension
            val entry = ModelCatalog.byId(id)
            ModelDescriptor(
                id = id,
                name = entry?.name ?: id,
                repository = entry?.repo ?: "local",
                filename = f.name,
                format = ModelFormat.GGUF,
                engineId = engine.engineId,
                quantization = QUANT.find(id)?.value?.uppercase(),
                fileSizeBytes = f.length(),
                contextLength = contextLength,
                license = entry?.license,
                downloaded = true,
                loaded = id == loaded,
                apiEnabled = id == loaded,
            )
        }
    }

    override suspend fun getModel(id: String): ModelDescriptor? = listModels().firstOrNull { it.id == id }

    /**
     * Decides whether a model runs partly on other phones of the mesh: given the file size and
     * whether it fits here alone, returns the split or null. Set by the app when mesh is on.
     */
    @Volatile
    var splitPlanner: (suspend (fileBytes: Long, fitsHere: Boolean) -> LayerSplit?)? = null

    /** Loads the model that was loaded last time, so a restart brings the server back as it was. */
    suspend fun restoreLastLoaded() {
        val id = prefs.getString(KEY_LAST_LOADED, null) ?: return
        if (loadedId.value == null && fileFor(id) != null) doLoad(id)
    }

    // ---- internals ----------------------------------------------------------------------

    private suspend fun doLoad(id: String, force: Boolean = false): Result<Unit> = loadMutex.withLock {
        val file = fileFor(id) ?: return Result.failure(ModelNotFoundException(id))
        if (loadedId.value == id && !force) return Result.success(Unit)
        gpuProbe.await()

        val memory = ActivityManager.MemoryInfo().also {
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(it)
        }
        // llama.cpp memory-maps the weights; above ~60% of RAM the system kills the app instead.
        val budget = memory.totalMem * MAX_RAM_SHARE
        val fits = file.length() <= budget
        val split = splitPlanner?.let { plan -> runCatching { plan(file.length(), fits) }.getOrNull() }
        if (split == null && !fits) {
            return Result.failure(
                IllegalStateException("${file.name} (${gb(file.length())}) is too large for this phone's ${gb(memory.totalMem)} RAM.")
            )
        }
        if (split != null && file.length() * (1 - split.remoteShare) > budget) {
            return Result.failure(
                IllegalStateException("${file.name} (${gb(file.length())}) is too large even split across the mesh.")
            )
        }

        loadingId.value = id
        val onGpu = split == null && gpu.value.enabled && gpuDevices.isNotEmpty()
        // commit(), not apply(): the flag must be on disk before native code can crash the process.
        if (onGpu) prefs.edit().putBoolean(KEY_GPU_LOAD_PENDING, true).commit()
        try {
            val result = engine.loadModel(
                ModelLoadConfig(
                    modelId = id,
                    modelPath = file.absolutePath,
                    contextLength = contextLength,
                    gpuLayers = if (onGpu) -1 else 0,
                    threads = threadCount(),
                    split = split,
                    draftCandidates = if (draft.value.enabled && !onGpu && split == null) {
                        draftCandidates(file, files.value, memory.totalMem).map { it.absolutePath }
                    } else {
                        emptyList()
                    },
                )
            )
            if (onGpu) prefs.edit().putBoolean(KEY_GPU_LOAD_PENDING, false).apply()
            return when (result) {
                ModelLoadResult.Success -> {
                    loadedId.value = id
                    gpu.update { it.copy(loadedOn = engine.getStatus().accelerator) }
                    val limit = engine.modelContextLimit()
                    ctx.update { it.copy(modelMax = limit) }
                    // A split model needs the other phones; never reload it on its own at start-up.
                    if (split == null) prefs.edit().putString(KEY_LAST_LOADED, id).apply()
                    else prefs.edit().remove(KEY_LAST_LOADED).apply()
                    Result.success(Unit)
                }
                is ModelLoadResult.Error -> {
                    loadedId.value = engine.getStatus().loadedModelId
                    Result.failure(IllegalStateException(result.message))
                }
            }
        } finally {
            loadingId.value = null
        }
    }

    private suspend fun unloadModel(id: String): Result<Unit> = loadMutex.withLock {
        if (loadedId.value != id) return Result.failure(IllegalStateException("$id is not loaded"))
        engine.unloadModel(id)
        loadedId.value = null
        gpu.update { it.copy(loadedOn = null) }
        ctx.update { it.copy(modelMax = null) }
        prefs.edit().remove(KEY_LAST_LOADED).apply()
        Result.success(Unit)
    }

    private fun startDownload(id: String, name: String, url: String, fileName: String, expectedBytes: Long) {
        if (fileFor(id) != null) {
            message.value = "$name is already on this phone."
            return
        }
        val partial = File(modelsDir, "$fileName.part").length()
        if (!hasSpaceFor(expectedBytes - partial)) return

        runTransfer(id, name, fileName, expectedBytes) { part, onProgress ->
            var have = part.length()
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "LLM-Mobile-Lighthouse")
                .apply { if (have > 0) header("Range", "bytes=$have-") }
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                if (response.code != 206) have = 0 // server ignored the range: start over
                val body = response.body ?: error("Empty response")
                val total = if (body.contentLength() >= 0) have + body.contentLength() else expectedBytes
                body.byteStream().use { copy(it, FileOutputStream(part, have > 0), have, onProgress, total) }
            }
        }
    }

    /** Streams into "<file>.part", checks the GGUF magic, then renames into place. */
    private fun runTransfer(
        id: String,
        name: String,
        fileName: String,
        total: Long,
        write: suspend (part: File, onProgress: (done: Long, total: Long) -> Unit) -> Unit,
    ) {
        if (jobs[id]?.isActive == true) return
        val part = File(modelsDir, "$fileName.part")
        transfers.update { it + (id to Transfer(id, name, part.length(), total)) }
        jobs[id] = scope.launch(Dispatchers.IO) {
            try {
                write(part) { done, t -> transfers.update { it + (id to Transfer(id, name, done, t)) } }
                val magic = part.inputStream().use { s -> ByteArray(4).also { s.read(it) } }
                if (!magic.contentEquals("GGUF".toByteArray())) {
                    part.delete()
                    error("not a GGUF model file")
                }
                if (!part.renameTo(File(modelsDir, fileName))) error("could not save the file")
                refreshFiles()
            } catch (e: CancellationException) {
                if (userCancelled.remove(id)) part.delete()
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Transfer of $fileName failed", e)
                message.value = "$name: ${e.message ?: "failed"}. Try again to resume."
            } finally {
                transfers.update { it - id }
                jobs.remove(id)
            }
        }
    }

    private suspend fun copy(
        input: InputStream,
        output: FileOutputStream,
        startAt: Long,
        onProgress: (Long, Long) -> Unit,
        total: Long = -1,
    ) {
        output.use { out ->
            val buffer = ByteArray(256 * 1024)
            var done = startAt
            var lastReport = 0L
            while (true) {
                coroutineContext.ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                done += n
                val now = System.currentTimeMillis()
                if (now - lastReport > 250) {
                    lastReport = now
                    onProgress(done, total)
                }
            }
            onProgress(done, total)
        }
    }

    private fun hasSpaceFor(bytes: Long): Boolean {
        val free = StatFs(modelsDir.path).availableBytes
        if (bytes > 0 && bytes + SPACE_MARGIN > free) {
            message.value = "Not enough storage: needs ${gb(bytes)}, ${gb(free)} free."
            return false
        }
        return true
    }

    private fun buildState(
        files: List<File>,
        transfers: Map<String, Transfer>,
        loading: String?,
        loaded: String?,
        msg: String?,
    ): ModelsUiState {
        val installedIds = files.map { it.nameWithoutExtension }.toSet()
        val onDevice = files.map { f ->
            val id = f.nameWithoutExtension
            val entry = ModelCatalog.byId(id)
            ModelItem(
                id = id,
                name = entry?.name ?: id,
                subtitle = listOfNotNull(entry?.publisher, QUANT.find(id)?.value?.uppercase()).joinToString(" · ").ifEmpty { f.name },
                sizeBytes = f.length(),
                status = when (id) {
                    loaded -> ModelItem.Status.Loaded
                    loading -> ModelItem.Status.Loading
                    else -> ModelItem.Status.Installed
                },
            )
        } + transfers.values.filter { it.id !in installedIds && ModelCatalog.byId(it.id) == null }.map { t ->
            ModelItem(
                id = t.id, name = t.name, subtitle = "Adding…", sizeBytes = t.total,
                status = ModelItem.Status.Downloading, progress = t.progressOrNull(),
            )
        }
        // A model already here in another quantization (an older Q4_K_M) is not offered again.
        val catalog = ModelCatalog.models.filter { m -> m.id !in installedIds && m.legacyIds.none { it in installedIds } }.map { m ->
            val t = transfers[m.id]
            ModelItem(
                id = m.id,
                name = m.name,
                subtitle = "${m.publisher} · ${m.license}",
                sizeBytes = m.sizeBytes,
                description = m.description,
                recommended = m.recommended,
                status = if (t != null) ModelItem.Status.Downloading else ModelItem.Status.Available,
                progress = t?.progressOrNull(),
            )
        }
        return ModelsUiState(
            onDevice = onDevice,
            catalog = catalog,
            freeBytes = StatFs(modelsDir.path).availableBytes,
            message = msg,
        )
    }

    private fun Transfer.progressOrNull(): Float? = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null

    private fun refreshFiles() {
        files.value = scanFiles()
    }

    private fun scanFiles(): List<File> =
        modelsDir.listFiles { f -> f.isFile && f.name.endsWith(".gguf", ignoreCase = true) }.orEmpty().sortedBy { it.name.lowercase() }

    private fun fileFor(id: String): File? = files.value.firstOrNull { it.nameWithoutExtension == id }

    private fun threadCount(): Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

    private fun gb(bytes: Long) = if (bytes >= 1L shl 30) "%.1f GB".format(bytes / (1L shl 30).toDouble()) else "${bytes shr 20} MB"

    private companion object {
        const val TAG = "ModelManager"
        const val KEY_LAST_LOADED = "last_loaded"
        const val KEY_GPU = "gpu_enabled"
        const val KEY_DRAFT = "draft_enabled"
        const val KEY_GPU_LOAD_PENDING = "gpu_load_pending"
        const val KEY_CONTEXT = "context_tokens"
        const val SPACE_MARGIN = 200L * 1024 * 1024
        val QUANT = Regex("""(?i)(?:IQ|Q)\d(?:_[A-Z0-9]+)*|BF16|F16|F32""")
    }
}
