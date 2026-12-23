package com.pdfixer.app.data

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.stream.JsonWriter
import com.pdfixer.app.domain.model.NormalizedPoint
import com.pdfixer.app.domain.model.OcrWord
import com.pdfixer.app.domain.model.ProjectDraft
import com.pdfixer.app.domain.model.normalizedQuadFromPoints
import com.pdfixer.app.domain.model.RulesFile
import com.pdfixer.app.domain.model.SavedRule
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * App-private storage for the working draft and the personal rule library.
 * Nothing here writes to the user's original PDF.
 */
class DraftStore(context: Context) {
    private val appContext = context.applicationContext
    private val gson = Gson()
    private val draftsRoot = File(appContext.filesDir, "drafts")
    private val currentDir = File(draftsRoot, "current")
    private val draftFile = File(currentDir, "draft.json")
    private val rulesFile = File(appContext.filesDir, "rules.json")

    val draftDirectory: File get() = currentDir
    val sourcePdfFile: File get() = File(currentDir, "source.pdf")

    /** Removes old working files and creates a fresh folder for a new PDF. */
    @Synchronized
    fun resetWorkspace() {
        currentDir.deleteRecursively()
        currentDir.mkdirs()
    }

    @Synchronized
    fun saveDraft(draft: ProjectDraft) {
        currentDir.mkdirs()
        val temp = File(currentDir, "draft.json.tmp")
        // Stream the JSON straight to the file instead of building one huge string.
        FileOutputStream(temp).bufferedWriter(Charsets.UTF_8).use { writer ->
            val json = JsonWriter(writer)
            gson.toJson(draft, ProjectDraft::class.java, json)
            json.flush()
        }
        try {
            Files.move(
                temp.toPath(),
                draftFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (e: Exception) {
            Files.move(temp.toPath(), draftFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    @Synchronized
    fun loadDraft(): ProjectDraft? {
        if (!draftFile.exists()) return null
        val draft = runCatching {
            draftFile.bufferedReader(Charsets.UTF_8).use { reader ->
                gson.fromJson(reader, ProjectDraft::class.java)
            }
        }
            .onFailure { Log.w(TAG, "Could not read draft", it) }
            .getOrNull() ?: return null
        if (draft.version != ProjectDraft.DRAFT_VERSION) return null
        if (draft.pages.isEmpty()) return null
        if (draft.pages.any { !File(it.imagePath).exists() }) return null
        return draft.withSafeWords()
    }

    /**
     * Drafts saved before word boxes or corner points existed have no such
     * fields. Gson sets missing lists to null, so fill them with safe values.
     */
    private fun ProjectDraft.withSafeWords(): ProjectDraft = copy(
        pages = pages.map { page ->
            page.copy(
                lines = page.lines.map { line ->
                    @Suppress("USELESS_CAST")
                    val rawWords = (line.words as List<OcrWord>?) ?: emptyList()
                    val words = rawWords.map { word ->
                        @Suppress("USELESS_CAST")
                        val wordCorners = (word.cornerPoints as List<NormalizedPoint>?) ?: emptyList()
                        word.copy(cornerPoints = normalizedQuadFromPoints(wordCorners)?.points().orEmpty())
                    }
                    @Suppress("USELESS_CAST")
                    val lineCorners = (line.cornerPoints as List<NormalizedPoint>?) ?: emptyList()
                    line.copy(
                        words = words,
                        cornerPoints = normalizedQuadFromPoints(lineCorners)?.points().orEmpty(),
                    )
                },
            )
        },
    )

    @Synchronized
    fun deleteDraft() {
        currentDir.deleteRecursively()
    }

    @Synchronized
    fun loadRules(): List<SavedRule> {
        if (!rulesFile.exists()) return emptyList()
        return runCatching {
            gson.fromJson(rulesFile.readText(Charsets.UTF_8), RulesFile::class.java)?.rules ?: emptyList()
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveRules(rules: List<SavedRule>) {
        val temp = File(appContext.filesDir, "rules.json.tmp")
        temp.writeText(gson.toJson(RulesFile(rules = rules)), Charsets.UTF_8)
        try {
            Files.move(
                temp.toPath(),
                rulesFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (e: Exception) {
            Files.move(temp.toPath(), rulesFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        private const val TAG = "PDFixerDraft"
    }
}
