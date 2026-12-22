package com.pdfixer.app.ui

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Process-wide editor session.
 *
 * The document state and the long-running jobs (import, export, AI fixes, photo
 * descriptions) live here, not in the screen ViewModel. If Android recreates
 * the activity or the user leaves the app, the work keeps going and the new
 * screen reads the same live state.
 */
internal object EditorSession {
    val state = MutableStateFlow(UiState())
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var app: Application
    var initialized = false

    var processingJob: Job? = null
    var exportJob: Job? = null
    var aiJob: Job? = null
    var photoJob: Job? = null
    var modelsJob: Job? = null
    var saveJob: Job? = null
    var syncJob: Job? = null

    var aiGeneration = 0L
    var messageCounter = 0L
    var chatMessageCounter = 0L
}
