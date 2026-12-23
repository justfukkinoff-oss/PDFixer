package com.pdfixer.app.ui

import com.pdfixer.app.domain.model.AiModelInfo
import com.pdfixer.app.domain.model.AiSettings
import com.pdfixer.app.domain.model.PendingPreview
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.ProgressInfo
import com.pdfixer.app.domain.model.SavedRule
import com.pdfixer.app.domain.model.SelectionInfo
import com.pdfixer.app.engine.AutoCleanSummary
import com.pdfixer.app.engine.FindOptions
import com.pdfixer.app.engine.ReviewQueueItem

enum class AppScreen { HOME, PROCESSING, EDITOR }

/** Single immutable UI state collected by Compose. Transient dialog input stays local in Compose. */
data class UiState(
    val initializing: Boolean = true,
    val screen: AppScreen = AppScreen.HOME,
    val dpi: Int = 250,
    val documentName: String = "",
    val pages: List<PdfPage> = emptyList(),
    val currentPageIndex: Int = 0,
    val rules: List<SavedRule> = emptyList(),
    val draftRecovered: Boolean = false,
    val processing: ProgressInfo? = null,
    val exportProgress: ProgressInfo? = null,
    val message: String? = null,
    val messageId: Long = 0L,
    val selection: SelectionInfo? = null,
    val selectionClearTick: Long = 0L,
    val spellcheckEnabled: Boolean = false,
    val aiSettings: AiSettings = AiSettings(),
    val aiBusyLabel: String? = null,
    val pendingPreview: PendingPreview? = null,
    val findOptions: FindOptions = FindOptions(),
    val nlInstruction: String = "",
    val nlError: String? = null,
    val nlSuggestions: List<String> = emptyList(),
    val editorText: String = "",
    val aiFixInstruction: String = "",
    val aiFixError: String? = null,
    val photoDescribeError: String? = null,
    val aiTesting: Boolean = false,
    val aiTestStatus: String? = null,
    val aiModels: List<AiModelInfo> = emptyList(),
    val aiModelsLoading: Boolean = false,
    val aiModelsError: String? = null,
    val aiModelsEndpoint: String = "",
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val reviewQueue: List<ReviewQueueItem> = emptyList(),
    val lastAutoCleanSummary: AutoCleanSummary? = null,
) {
    val currentPage: PdfPage? get() = pages.getOrNull(currentPageIndex)
    val enabledRuleCount: Int get() = rules.count { it.enabled }
    val hasBusyExport: Boolean get() = exportProgress != null
}
