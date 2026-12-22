package com.pdfixer.app.ui

import com.pdfixer.app.domain.model.AiModelInfo
import com.pdfixer.app.domain.model.AiSession
import com.pdfixer.app.domain.model.AiSettings
import com.pdfixer.app.domain.model.ChunkStatus
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.PhotoSession
import com.pdfixer.app.domain.model.ProgressInfo
import com.pdfixer.app.domain.model.ThemeMode
import com.pdfixer.app.engine.FindOptions

enum class ChatRole { USER, ASSISTANT }

/** One bubble in the "Fix with AI" chat. */
data class AiChatMessage(
    val id: Long,
    val role: ChatRole,
    val text: String = "",
    /** Tail of the model's text reply, for the chat bubble while it streams. */
    val streamingText: String = "",
    /** Accumulated thinking text when the model reports it. */
    val thinking: String = "",
    val isStreaming: Boolean = false,
    val isError: Boolean = false,
    val error: String? = null,
    val progressLabel: String? = null,
    val canRetry: Boolean = false,
    val completedChunks: Int = 0,
    val totalChunks: Int = 0,
)

/** Single immutable UI state collected by Compose. Transient input stays local in Compose. */
data class UiState(
    val initializing: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val dpi: Int = 300,
    val documentName: String = "",
    val pages: List<PdfPage> = emptyList(),
    val editorText: String = "",
    val importing: Boolean = false,
    val processing: ProgressInfo? = null,
    val draftRecovered: Boolean = false,
    val message: String? = null,
    val messageId: Long = 0L,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val spellcheckEnabled: Boolean = false,
    val findOpen: Boolean = false,
    val findOptions: FindOptions = FindOptions(),
    val findMatchCount: Int = 0,
    val findError: String? = null,
    val aiSettings: AiSettings = AiSettings(),
    val aiModels: List<AiModelInfo> = emptyList(),
    val aiModelsLoading: Boolean = false,
    val aiModelsError: String? = null,
    val aiModelsEndpoint: String = "",
    val aiTesting: Boolean = false,
    val aiTestStatus: String? = null,
    val aiChatOpen: Boolean = false,
    val aiMessages: List<AiChatMessage> = emptyList(),
    val aiSession: AiSession? = null,
    val photoSession: PhotoSession? = null,
    val photoPickerOpen: Boolean = false,
    val aiRunning: Boolean = false,
    val aiStatus: String? = null,
    val aiDonePrompt: Boolean = false,
    val boxPreviewOpen: Boolean = false,
    val exportProgress: ProgressInfo? = null,
) {
    val hasDocument: Boolean get() = pages.isNotEmpty()
    val hasBusyExport: Boolean get() = exportProgress != null
    val pendingAiParts: Int get() = aiSession?.chunks?.count { it.status != ChunkStatus.DONE } ?: 0
    val totalAiParts: Int get() = aiSession?.chunks?.size ?: 0
    val pendingPhotoParts: Int get() = photoSession?.items?.count { it.status != ChunkStatus.DONE } ?: 0
}
