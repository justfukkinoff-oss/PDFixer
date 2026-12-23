package com.pdfixer.app.localai

import android.app.Application
import android.content.Context
import android.os.StatFs
import android.os.SystemClock
import com.pdfixer.app.localai.LocalModelCatalog.HfFile
import com.pdfixer.app.localai.LocalModelCatalog.HfRepo
import com.pdfixer.app.localai.LocalModelCatalog.OllamaModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class LocalModelInfo(
    val fileName: String,
    val displayName: String,
    val sizeBytes: Long,
    val path: String,
)

data class LocalDownload(
    val fileName: String,
    val label: String,
    val bytes: Long,
    val totalBytes: Long,
    val active: Boolean = true,
    val error: String? = null,
) {
    val fraction: Float?
        get() = if (totalBytes > 0) (bytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null
}

data class LocalModelsState(
    val models: List<LocalModelInfo> = emptyList(),
    val download: LocalDownload? = null,
    val downloadError: String? = null,
    val message: String? = null,
    val hfResults: List<HfRepo> = emptyList(),
    val hfQuery: String = "",
    val hfLoading: Boolean = false,
    val hfError: String? = null,
    val hfFilesRepo: String = "",
    val hfFiles: List<HfFile> = emptyList(),
    val hfFilesLoading: Boolean = false,
    val hfFilesError: String? = null,
    val ollamaRef: String = "",
    val ollamaModel: OllamaModel? = null,
    val ollamaLoading: Boolean = false,
    val ollamaError: String? = null,
)

/**
 * Owns downloaded GGUF models in app storage and downloads new ones from
 * HuggingFace or the Ollama registry. Work runs in a process-wide scope so a
 * download keeps going when the model dialog closes.
 */
object LocalModelHub {
    private const val USER_AGENT = "PDFixer/1.1 (Android)"
    private const val FREE_SPACE_MARGIN_BYTES = 250L * 1024L * 1024L

    private lateinit var appContext: Context
    private var initialized = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(LocalModelsState())
    val state: StateFlow<LocalModelsState> = _state.asStateFlow()
    private var downloadJob: Job? = null

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val modelsDir: File
        get() = File(appContext.filesDir, "local_models")

    fun init(application: Application) {
        if (initialized) return
        appContext = application.applicationContext
        initialized = true
        refresh()
    }

    fun refresh() {
        if (!initialized) return
        scope.launch {
            _state.update { it.copy(models = listModels()) }
        }
    }

    private fun listModels(): List<LocalModelInfo> {
        val files = modelsDir.listFiles { file ->
            file.isFile && file.name.endsWith(".gguf", ignoreCase = true)
        } ?: return emptyList()
        return files
            .sortedBy { it.name.lowercase() }
            .map { file ->
                LocalModelInfo(
                    fileName = file.name,
                    displayName = file.name.removeSuffix(".gguf").removeSuffix(".GGUF"),
                    sizeBytes = file.length(),
                    path = file.absolutePath,
                )
            }
    }

    fun modelPath(fileName: String): File? {
        if (!isSafeName(fileName)) return null
        val file = File(modelsDir, fileName)
        if (!file.isFile || file.length() == 0L) return null
        return file
    }

    fun hasModel(fileName: String): Boolean = modelPath(fileName) != null

    fun deleteModel(fileName: String) {
        if (!isSafeName(fileName)) return
        val file = File(modelsDir, fileName)
        file.delete()
        File(modelsDir, "$fileName.part").delete()
        scope.launch {
            _state.update {
                it.copy(
                    models = listModels(),
                    message = "Removed $fileName from this phone.",
                    downloadError = null,
                )
            }
        }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null, downloadError = null) }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    fun searchHuggingFace(query: String) {
        if (!initialized) return
        val clean = query.trim()
        if (clean.isEmpty()) {
            _state.update { it.copy(hfError = "Type a name to search, for example qwen3 gguf.") }
            return
        }
        _state.update {
            it.copy(
                hfQuery = clean,
                hfLoading = true,
                hfError = null,
                hfResults = emptyList(),
                hfFilesRepo = "",
                hfFiles = emptyList(),
                hfFilesError = null,
            )
        }
        scope.launch {
            try {
                val body = httpGet(LocalModelCatalog.hfSearchUrl(clean))
                val results = LocalModelCatalog.parseHfSearch(body)
                _state.update {
                    it.copy(
                        hfLoading = false,
                        hfResults = results,
                        hfError = if (results.isEmpty()) "No GGUF models matched \"$clean\". Try another word." else null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _state.update {
                    it.copy(hfLoading = false, hfError = e.message ?: "HuggingFace search failed. Check your connection.")
                }
            }
        }
    }

    fun loadHuggingFaceFiles(repo: String) {
        if (!initialized) return
        val clean = repo.trim().trim('/')
        if (clean.isEmpty()) return
        _state.update {
            it.copy(
                hfFilesRepo = clean,
                hfFilesLoading = true,
                hfFilesError = null,
                hfFiles = emptyList(),
            )
        }
        scope.launch {
            try {
                val body = httpGet(LocalModelCatalog.hfTreeUrl(clean))
                val files = LocalModelCatalog.parseHfTree(clean, body)
                _state.update {
                    it.copy(
                        hfFilesLoading = false,
                        hfFiles = files,
                        hfFilesError = if (files.isEmpty()) "This repository has no single-file GGUF weights." else null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _state.update {
                    it.copy(hfFilesLoading = false, hfFilesError = e.message ?: "Could not read the model files.")
                }
            }
        }
    }

    fun downloadHuggingFace(repo: String, file: HfFile) {
        val url = LocalModelCatalog.hfDownloadUrl(repo, file.path)
        startDownload(
            fileName = file.fileName,
            label = file.path.substringAfterLast('/'),
            url = url,
            expectedBytes = file.sizeBytes,
            sourceName = "HuggingFace",
        )
    }

    fun inspectOllama(reference: String) {
        if (!initialized) return
        val clean = reference.trim()
        val manifestUrl = LocalModelCatalog.ollamaManifestUrl(clean)
        if (manifestUrl == null) {
            _state.update {
                it.copy(
                    ollamaModel = null,
                    ollamaError = "Enter a model name like qwen3:1.7b or llama3.2:3b.",
                )
            }
            return
        }
        _state.update {
            it.copy(
                ollamaRef = clean,
                ollamaLoading = true,
                ollamaError = null,
                ollamaModel = null,
            )
        }
        scope.launch {
            try {
                val body = httpGet(manifestUrl, "application/vnd.docker.distribution.manifest.v2+json")
                val model = LocalModelCatalog.parseOllamaManifest(clean, body)
                _state.update { it.copy(ollamaLoading = false, ollamaModel = model, ollamaError = null) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _state.update {
                    it.copy(ollamaLoading = false, ollamaModel = null, ollamaError = e.message ?: "Could not find this Ollama model.")
                }
            }
        }
    }

    fun downloadOllama() {
        val model = _state.value.ollamaModel
        if (model == null) {
            _state.update { it.copy(ollamaError = "Check the Ollama model first, then tap Download.") }
            return
        }
        startDownload(
            fileName = model.fileName,
            label = model.displayName,
            url = model.blobUrl,
            expectedBytes = model.sizeBytes,
            sourceName = "Ollama",
        )
    }

    private fun startDownload(
        fileName: String,
        label: String,
        url: String,
        expectedBytes: Long,
        sourceName: String,
    ) {
        if (!initialized) return
        if (downloadJob?.isActive == true) {
            _state.update { it.copy(downloadError = "A download is already running. Wait for it or cancel it first.") }
            return
        }
        val cleanName = LocalModelCatalog.safeFileName(fileName)
        val target = File(modelsDir, cleanName)
        val part = File(modelsDir, "$cleanName.part")
        val knownSize = expectedBytes.coerceAtLeast(0L)
        if (knownSize > 0 && !hasFreeSpace(knownSize)) {
            val available = availableBytes()
            _state.update {
                it.copy(
                    downloadError = "Not enough free space. This model needs ${LocalModelCatalog.formatBytes(knownSize)} and the phone has ${LocalModelCatalog.formatBytes(available)} free.",
                    message = null,
                )
            }
            return
        }

        _state.update {
            it.copy(
                downloadError = null,
                message = null,
                download = LocalDownload(
                    fileName = cleanName,
                    label = label,
                    bytes = if (part.exists()) part.length() else 0L,
                    totalBytes = knownSize,
                ),
            )
        }
        val callRef = AtomicReference<Call?>()
        val job = scope.launch {
            try {
                modelsDir.mkdirs()
                downloadToPart(
                    url = url,
                    part = part,
                    knownSize = knownSize,
                    sourceName = sourceName,
                    callRef = callRef,
                )
                if (!looksLikeGguf(part)) {
                    part.delete()
                    throw LocalDownloadException("The downloaded file is not a GGUF model. Pick a GGUF file instead.")
                }
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) {
                    part.copyTo(target, overwrite = true)
                    part.delete()
                }
                _state.update {
                    it.copy(
                        download = null,
                        models = listModels(),
                        message = "Downloaded $label. Tap Use to pick it for text fixes.",
                        downloadError = null,
                    )
                }
            } catch (ce: CancellationException) {
                _state.update {
                    it.copy(
                        download = null,
                        message = "Download stopped. The partial file is kept, so the same download can continue later.",
                    )
                }
                throw ce
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        download = null,
                        downloadError = e.message ?: "The download failed. Check your connection and try again.",
                    )
                }
            } finally {
                _state.update { it.copy(models = listModels()) }
            }
        }
        downloadJob = job
        job.invokeOnCompletion { callRef.get()?.cancel() }
    }

    private suspend fun downloadToPart(
        url: String,
        part: File,
        knownSize: Long,
        sourceName: String,
        callRef: AtomicReference<Call?>,
    ) {
        var retry = true
        var allowRetry = true
        while (retry) {
            retry = false
            var resume = part.exists() && part.length() > 0
            var existing = if (resume) part.length() else 0L
            if (!resume && part.exists()) part.delete()
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "*/*")
            if (existing > 0) builder.header("Range", "bytes=$existing-")
            val call = client.newCall(builder.build())
            callRef.set(call)
            call.execute().use { response ->
                if (response.code == 416 && resume && allowRetry) {
                    part.delete()
                    allowRetry = false
                    retry = true
                    return@use
                }
                val code = response.code
                if (code != 200 && code != 206) {
                    throw LocalDownloadException(httpErrorMessage(code, sourceName))
                }
                if (code == 200 && existing > 0) {
                    existing = 0
                    resume = false
                }
                val body = response.body ?: throw LocalDownloadException("$sourceName returned an empty download.")
                val serverLength = body.contentLength()
                val total = when {
                    serverLength >= 0 -> existing + serverLength
                    else -> knownSize
                }
                val append = code == 206 && existing > 0
                var written = if (append) existing else 0L
                var lastUpdate = 0L
                FileOutputStream(part, append).use { out ->
                    val source = body.source()
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = source.read(buffer)
                        if (read < 0) break
                        if (read > 0) {
                            out.write(buffer, 0, read)
                            written += read
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastUpdate >= 300L) {
                                lastUpdate = now
                                _state.update { state ->
                                    state.copy(
                                        download = state.download?.copy(
                                            bytes = written,
                                            totalBytes = if (total > 0) total else state.download.totalBytes,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                    out.flush()
                }
                _state.update { state ->
                    state.copy(
                        download = state.download?.copy(
                            bytes = written,
                            totalBytes = if (total > 0) written else 0L,
                        ),
                    )
                }
            }
        }
    }

    private fun looksLikeGguf(file: File): Boolean {
        if (!file.isFile || file.length() < 4L) return false
        return runCatching {
            file.inputStream().use { input ->
                val magic = ByteArray(4)
                if (input.read(magic) != 4) return@use false
                String(magic, Charsets.US_ASCII) == "GGUF"
            }
        }.getOrDefault(false)
    }

    private fun httpGet(url: String, accept: String = "application/json"): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", accept)
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw LocalDownloadException(httpErrorMessage(response.code, sourceNameFor(url)))
            }
            return body
        }
    }

    private fun sourceNameFor(url: String): String =
        if (url.contains("huggingface.co", ignoreCase = true)) "HuggingFace" else "Ollama"

    private fun httpErrorMessage(code: Int, source: String): String = when (code) {
        401, 403 -> "$source refused access ($code). This model may need a login or a license acceptance on the website."
        404 -> "$source could not find this model (404). Check the name or address."
        416 -> "$source could not continue the partial download."
        in 500..599 -> "$source had a problem ($code). Try again in a moment."
        else -> "$source refused the request ($code)."
    }

    private fun availableBytes(): Long = runCatching {
        val stat = StatFs(appContext.filesDir.path)
        stat.availableBytes
    }.getOrDefault(0L)

    private fun hasFreeSpace(neededBytes: Long): Boolean =
        availableBytes() >= neededBytes + FREE_SPACE_MARGIN_BYTES

    private fun isSafeName(fileName: String): Boolean {
        if (fileName.isBlank() || fileName.length > 140) return false
        if (fileName.contains('/') || fileName.contains('\\') || fileName.contains("..")) return false
        return fileName.endsWith(".gguf", ignoreCase = true)
    }

    private class LocalDownloadException(message: String) : Exception(message)
}
