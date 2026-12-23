package com.pdfixer.app.localai

import com.pdfixer.app.domain.model.AiSettings
import com.pdfixer.app.domain.model.AiTextBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalModelCatalogTest {

    @Test
    fun parsesHuggingFaceSearchResults() {
        val body = """
            [
              {"id":"unsloth/Qwen3-1.7B-GGUF","downloads":120000,"likes":340},
              {"id":"bartowski/Llama-3.2-3B-Instruct-GGUF","downloads":5000,"likes":12},
              {"object":"model"}, {"id":""}
            ]
        """.trimIndent()
        val repos = LocalModelCatalog.parseHfSearch(body)
        assertEquals(2, repos.size)
        assertEquals("unsloth/Qwen3-1.7B-GGUF", repos[0].id)
        assertEquals(120000, repos[0].downloads)
        assertEquals(340, repos[0].likes)
        assertTrue(LocalModelCatalog.parseHfSearch("not json").isEmpty())
    }

    @Test
    fun parsesHuggingFaceTreeAndSkipsSplitFiles() {
        val body = """
            [
              {"type":"file","path":"README.md","size":1200},
              {"type":"file","path":"Qwen3-1.7B-Q8_0.gguf","size":2000000000},
              {"type":"file","path":"Qwen3-1.7B-Q4_K_M.gguf","size":1100000000},
              {"type":"file","path":"Qwen3-1.7B-Q4_K_M-00001-of-00002.gguf","size":900000000},
              {"type":"file","path":"Qwen3-1.7B-Q4_K_M-00002-of-00002.gguf","size":200000000},
              {"type":"directory","path":"sub"},
              {"type":"file","path":"lfs-model.gguf","lfs":{"size":700000000,"pointerSize":135}}
            ]
        """.trimIndent()
        val files = LocalModelCatalog.parseHfTree("unsloth/Qwen3-1.7B-GGUF", body)
        assertEquals(3, files.size)
        assertEquals("lfs-model.gguf", files[0].path)
        assertEquals(700000000L, files[0].sizeBytes)
        assertEquals("Qwen3-1.7B-Q4_K_M.gguf", files[1].path)
        assertEquals(1100000000L, files[1].sizeBytes)
        assertEquals("Qwen3-1.7B-Q8_0.gguf", files[2].path)
        assertEquals("Qwen3-1.7B-Q4_K_M.gguf", files[1].fileName)
    }

    @Test
    fun buildsHuggingFaceUrls() {
        assertEquals(
            "https://huggingface.co/api/models?search=qwen3%20gguf&filter=gguf&sort=downloads&direction=-1&limit=20",
            LocalModelCatalog.hfSearchUrl("qwen3 gguf"),
        )
        assertEquals(
            "https://huggingface.co/api/models/unsloth/Qwen3-1.7B-GGUF/tree/main?recursive=true&limit=1000",
            LocalModelCatalog.hfTreeUrl("unsloth/Qwen3-1.7B-GGUF"),
        )
        assertEquals(
            "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf",
            LocalModelCatalog.hfDownloadUrl("unsloth/Qwen3-1.7B-GGUF", "Qwen3-1.7B-Q4_K_M.gguf"),
        )
    }

    @Test
    fun parsesOllamaReferencesAndManifest() {
        assertEquals("qwen3" to "1.7b", LocalModelCatalog.parseOllamaReference("qwen3:1.7b"))
        assertEquals("llama3.2" to "latest", LocalModelCatalog.parseOllamaReference("llama3.2"))
        assertEquals("user/model" to "q4", LocalModelCatalog.parseOllamaReference("user/model:q4"))
        assertEquals("qwen3" to "latest", LocalModelCatalog.parseOllamaReference("qwen3:latest"))
        assertNull(LocalModelCatalog.parseOllamaReference("bad name!"))
        assertEquals(
            "https://registry.ollama.ai/v2/library/qwen3/manifests/1.7b",
            LocalModelCatalog.ollamaManifestUrl("qwen3:1.7b"),
        )
        assertEquals(
            "https://registry.ollama.ai/v2/user/model/manifests/q4",
            LocalModelCatalog.ollamaManifestUrl("user/model:q4"),
        )

        val body = """
            {
              "schemaVersion": 2,
              "mediaType": "application/vnd.docker.distribution.manifest.v2+json",
              "layers": [
                {"mediaType":"application/vnd.ollama.image.model","digest":"sha256:abc123","size":1100000000},
                {"mediaType":"application/vnd.ollama.image.template","digest":"sha256:def456","size":1200}
              ]
            }
        """.trimIndent()
        val model = LocalModelCatalog.parseOllamaManifest("qwen3:1.7b", body)
        assertEquals("qwen3:1.7b", model.displayName)
        assertEquals("sha256:abc123", model.digest)
        assertEquals(1100000000L, model.sizeBytes)
        assertEquals("ollama-qwen3-1.7b.gguf", model.fileName)
        assertEquals(
            "https://registry.ollama.ai/v2/library/qwen3/blobs/sha256:abc123",
            model.blobUrl,
        )
    }

    @Test
    fun rejectsOllamaManifestsWithoutSingleGgufLayer() {
        val empty = """{"layers":[{"mediaType":"application/vnd.ollama.image.template","digest":"sha256:aaa","size":10}]}"""
        val missing = runCatching { LocalModelCatalog.parseOllamaManifest("qwen3:1.7b", empty) }.exceptionOrNull()
        assertTrue(missing is IllegalArgumentException)

        val split = """
            {"layers":[
              {"mediaType":"application/vnd.ollama.image.model","digest":"sha256:aaa","size":10},
              {"mediaType":"application/vnd.ollama.image.model","digest":"sha256:bbb","size":10}
            ]}
        """.trimIndent()
        val splitError = runCatching { LocalModelCatalog.parseOllamaManifest("qwen3:1.7b", split) }.exceptionOrNull()
        assertTrue(splitError is IllegalArgumentException)
    }

    @Test
    fun makesSafeFileNamesAndReadableSizes() {
        assertEquals("Qwen3-1.7B-Q4_K_M.gguf", LocalModelCatalog.safeFileName("sub/dir/Qwen3-1.7B-Q4_K_M.gguf"))
        assertEquals("my_model.gguf", LocalModelCatalog.safeFileName("my model!"))
        assertEquals("model.gguf", LocalModelCatalog.safeFileName("..."))
        assertEquals("qwen3.gguf", LocalModelCatalog.safeFileName("qwen3"))
        assertEquals("1.5 GB", LocalModelCatalog.formatBytes(1610612736L))
        assertEquals("500 MB", LocalModelCatalog.formatBytes(524288000L))
        assertEquals("unknown size", LocalModelCatalog.formatBytes(0L))
    }

    @Test
    fun settingsSeparateLocalTextFromVisionProvider() {
        val localText = AiSettings(
            textBackend = AiTextBackend.LOCAL,
            localModel = "qwen3-1.7b.gguf",
            visionEndpoint = "",
            visionModel = "",
            hasKey = true,
        )
        assertTrue(localText.usesLocalText)
        assertTrue(localText.hasTextAccess)
        assertEquals("qwen3-1.7b.gguf", localText.textModelLabel)
        assertFalse(localText.hasVisionAccess)
        assertTrue(localText.effectiveVisionModel.isEmpty())

        val localWithVision = localText.copy(
            visionEndpoint = "https://openrouter.ai/api/v1/chat/completions",
            visionModel = "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
            hasVisionKey = true,
        )
        assertTrue(localWithVision.hasVisionAccess)
        assertFalse(localWithVision.visionUsesTextProvider)
        assertEquals("OpenRouter", localWithVision.visionProviderName)
        assertEquals(
            "https://openrouter.ai/api/v1/chat/completions",
            localWithVision.forVision().endpoint,
        )
        assertEquals("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free", localWithVision.forVision().model)

        // A different photo provider without its own key is not ready, even when a text key exists.
        assertFalse(localWithVision.copy(hasVisionKey = false).hasVisionAccess)

        val sharedProvider = AiSettings(
            endpoint = "https://openrouter.ai/api/v1/chat/completions",
            model = "text-model",
            visionModel = "",
            hasKey = true,
        )
        assertTrue(sharedProvider.hasVisionAccess)
        assertEquals("text-model", sharedProvider.effectiveVisionModel)
        assertTrue(sharedProvider.visionUsesTextProvider)
    }
}
