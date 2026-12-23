package com.pdfixer.app.localai

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URLEncoder
import kotlin.math.roundToLong

/**
 * Pure helpers for local GGUF model downloads: HuggingFace search and file
 * lists, Ollama registry manifests, file names, and size labels.
 *
 * No Android classes live here, so every parser can run in a unit test.
 */
object LocalModelCatalog {

    data class HfRepo(
        val id: String,
        val downloads: Int = 0,
        val likes: Int = 0,
    )

    data class HfFile(
        val path: String,
        val sizeBytes: Long,
        val fileName: String,
    )

    data class OllamaLayer(
        val mediaType: String,
        val digest: String,
        val sizeBytes: Long,
    )

    data class OllamaModel(
        val reference: String,
        val displayName: String,
        val digest: String,
        val sizeBytes: Long,
        val fileName: String,
        val blobUrl: String,
    )

    const val HF_API = "https://huggingface.co/api"
    const val HF_SITE = "https://huggingface.co"
    const val OLLAMA_REGISTRY = "https://registry.ollama.ai"

    private val SPLIT_GGUF = Regex("""-\d{5}-of-\d{5}\.gguf$""", RegexOption.IGNORE_CASE)
    private val REFERENCE = Regex("""^([A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)?)(?::([A-Za-z0-9._-]+))?$""")

    fun hfSearchUrl(query: String): String {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
        return "$HF_API/models?search=$encoded&filter=gguf&sort=downloads&direction=-1&limit=20"
    }

    fun hfTreeUrl(repo: String): String {
        val clean = repo.trim().trim('/')
        return "$HF_API/models/${encodePath(clean)}/tree/main?recursive=true&limit=1000"
    }

    fun hfDownloadUrl(repo: String, path: String): String {
        return "$HF_SITE/${encodePath(repo.trim().trim('/'))}/resolve/main/${encodePath(path.trim().trimStart('/'))}"
    }

    /** Parses `GET /api/models?filter=gguf` results. Junk items are skipped. */
    fun parseHfSearch(body: String): List<HfRepo> {
        val array = runCatching { JsonParser.parseString(body) }.getOrNull() as? JsonArray ?: return emptyList()
        val result = LinkedHashMap<String, HfRepo>()
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val id = obj.stringOrNull("id")?.trim().orEmpty()
            if (id.isEmpty() || id.length > 200 || id in result) continue
            result[id] = HfRepo(
                id = id,
                downloads = obj.longOrNull("downloads")?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: 0,
                likes = obj.longOrNull("likes")?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: 0,
            )
        }
        return result.values.toList()
    }

    /**
     * Parses a HuggingFace repository tree and keeps single-file `.gguf`
     * weights. Split files (`-00001-of-00002.gguf`) are left out because
     * llama.cpp cannot open one part alone.
     */
    fun parseHfTree(repo: String, body: String): List<HfFile> {
        val array = runCatching { JsonParser.parseString(body) }.getOrNull() as? JsonArray ?: return emptyList()
        val files = ArrayList<HfFile>()
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val type = obj.stringOrNull("type")?.lowercase()
            if (type != null && type != "file") continue
            val path = obj.stringOrNull("path")?.trim().orEmpty()
            if (path.isEmpty()) continue
            val lower = path.lowercase()
            if (!lower.endsWith(".gguf")) continue
            if (SPLIT_GGUF.containsMatchIn(path)) continue
            val size = obj.longOrNull("size") ?: lfsSize(obj) ?: 0L
            files += HfFile(
                path = path,
                sizeBytes = size.coerceAtLeast(0L),
                fileName = safeFileName(path.substringAfterLast('/')),
            )
        }
        return files.sortedWith(compareBy({ it.sizeBytes <= 0L }, { it.sizeBytes }, { it.path }))
    }

    private fun lfsSize(obj: JsonObject): Long? {
        val lfs = obj.get("lfs") as? JsonObject ?: return null
        return lfs.longOrNull("size")
    }

    /** Accepts `name`, `name:tag`, `user/name:tag`, or `library/name:tag`. */
    fun parseOllamaReference(raw: String): Pair<String, String>? {
        var clean = raw.trim()
        for (prefix in listOf("https://ollama.com/library/", "https://ollama.com/", "ollama.com/library/", "http://localhost:11434/library/")) {
            if (clean.startsWith(prefix, ignoreCase = true)) {
                clean = clean.substring(prefix.length)
            }
        }
        clean = clean.trim('/')
        val match = REFERENCE.matchEntire(clean) ?: return null
        val name = match.groupValues[1].removePrefix("library/")
        val tag = match.groupValues[2].ifBlank { "latest" }
        if (name.isEmpty() || name.contains("..")) return null
        return name to tag
    }

    fun ollamaManifestUrl(reference: String): String? {
        val (name, tag) = parseOllamaReference(reference) ?: return null
        val path = if (name.contains('/')) name else "library/$name"
        return "$OLLAMA_REGISTRY/v2/$path/manifests/$tag"
    }

    fun ollamaBlobUrl(reference: String, digest: String): String? {
        val (name, _) = parseOllamaReference(reference) ?: return null
        if (digest.isBlank() || digest.contains('/') || digest.contains("..")) return null
        val path = if (name.contains('/')) name else "library/$name"
        return "$OLLAMA_REGISTRY/v2/$path/blobs/$digest"
    }

    /** Parses an Ollama registry manifest. Throws with a user-readable reason. */
    fun parseOllamaManifest(reference: String, body: String): OllamaModel {
        val (name, tag) = parseOllamaReference(reference)
            ?: throw IllegalArgumentException("Enter a model name like qwen3:1.7b or llama3.2:3b.")
        val root = runCatching { JsonParser.parseString(body) }.getOrNull() as? JsonObject
            ?: throw IllegalArgumentException("Ollama did not return a model manifest. Check the model name.")
        val layers = root.get("layers") as? JsonArray
        val modelLayers = ArrayList<OllamaLayer>()
        if (layers != null) {
            for (element in layers) {
                val obj = element as? JsonObject ?: continue
                val media = obj.stringOrNull("mediaType").orEmpty()
                if (media != "application/vnd.ollama.image.model") continue
                val digest = obj.stringOrNull("digest").orEmpty().trim()
                if (digest.isEmpty()) continue
                modelLayers += OllamaLayer(
                    mediaType = media,
                    digest = digest,
                    sizeBytes = obj.longOrNull("size") ?: 0L,
                )
            }
        }
        if (modelLayers.isEmpty()) {
            throw IllegalArgumentException("This Ollama model has no GGUF file in its manifest.")
        }
        if (modelLayers.size > 1) {
            throw IllegalArgumentException("This Ollama model is split into several GGUF files. Pick a single-file model.")
        }
        val layer = modelLayers.single()
        val blobUrl = ollamaBlobUrl(reference, layer.digest)
            ?: throw IllegalArgumentException("Ollama returned an invalid file digest.")
        val display = "$name:$tag"
        return OllamaModel(
            reference = display,
            displayName = display,
            digest = layer.digest,
            sizeBytes = layer.sizeBytes.coerceAtLeast(0L),
            fileName = safeFileName("ollama-${name.replace('/', '-')}-$tag.gguf"),
            blobUrl = blobUrl,
        )
    }

    /** Makes a safe local file name that always ends with `.gguf`. */
    fun safeFileName(raw: String): String {
        var name = raw.trim().substringAfterLast('/')
        name = name.replace(Regex("""[^A-Za-z0-9._-]"""), "_").replace(Regex("_+"), "_").trim('_', '.')
        if (name.length > 110) name = name.take(110).trim('_', '.')
        if (name.isEmpty()) name = "model"
        if (!name.endsWith(".gguf", ignoreCase = true)) name = "$name.gguf"
        return name
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "unknown size"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return "${formatOne(kb)} KB"
        val mb = kb / 1024.0
        if (mb < 1024.0) return "${formatOne(mb)} MB"
        return "${formatOne(mb / 1024.0)} GB"
    }

    private fun formatOne(value: Double): String {
        val rounded = (value * 10.0).roundToLong() / 10.0
        return if (rounded == rounded.toLong().toDouble()) rounded.toLong().toString() else rounded.toString()
    }

    private fun encodePath(value: String): String = value.split('/').joinToString("/") { segment ->
        URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
    }

    private fun JsonObject.stringOrNull(name: String): String? {
        val element = get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        return runCatching { element.asString }.getOrNull()
    }

    private fun JsonObject.longOrNull(name: String): Long? {
        val element = get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        if (!primitive.isNumber && !primitive.isString) return null
        return runCatching { primitive.asLong }.getOrNull()
    }
}
