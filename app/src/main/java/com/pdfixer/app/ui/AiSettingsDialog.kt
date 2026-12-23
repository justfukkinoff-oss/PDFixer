package com.pdfixer.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pdfixer.app.domain.model.AiModelInfo
import com.pdfixer.app.domain.model.AiReasoningLevel
import com.pdfixer.app.domain.model.AiSettings
import com.pdfixer.app.domain.model.AiTextBackend
import com.pdfixer.app.engine.ai.AiModelCatalog
import com.pdfixer.app.localai.LocalModelCatalog
import com.pdfixer.app.localai.LocalModelHub
import java.net.URL

/**
 * Optional AI settings. Text fixes can use a provider API with your own key or
 * a local GGUF model that runs on the phone. Photo descriptions always use a
 * provider API, and can point to a different provider with its own key.
 *
 * Keys typed here stay in local Compose state only until Save. The ViewModel
 * encrypts them with Android Keystore and never puts them into the UI state or
 * a draft file. The dialog is an in-window overlay with safe insets, so Save
 * and Cancel stay above the navigation bar.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiSettingsDialog(
    settings: AiSettings,
    onDismiss: () -> Unit,
    onSave: (
        settings: AiSettings,
        textApiKey: String?,
        removeTextKey: Boolean,
        visionApiKey: String?,
        removeVisionKey: Boolean,
    ) -> Unit,
    models: List<AiModelInfo> = emptyList(),
    modelsLoading: Boolean = false,
    modelsError: String? = null,
    modelsEndpoint: String = "",
    onLoadModels: ((endpoint: String, apiKey: String?, useVisionKey: Boolean) -> Unit)? = null,
    testing: Boolean = false,
    testStatus: String? = null,
    onTest: ((endpoint: String, model: String, apiKey: String?, reasoningLevel: AiReasoningLevel, useVisionKey: Boolean) -> Unit)? = null,
    onClearTest: () -> Unit = {},
) {
    val hub by LocalModelHub.state.collectAsState()
    var textBackend by remember { mutableStateOf(settings.textBackend) }
    var endpoint by remember { mutableStateOf(settings.endpoint) }
    var model by remember { mutableStateOf(settings.model) }
    var localModel by remember { mutableStateOf(settings.localModel) }
    var reasoningLevel by remember { mutableStateOf(settings.reasoningLevel) }
    var visionEndpoint by remember { mutableStateOf(settings.visionEndpoint) }
    var visionModel by remember { mutableStateOf(settings.visionModel) }
    var apiKey by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var visionKey by remember { mutableStateOf("") }
    var showVisionKey by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var visionQuery by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    var showLocalModels by remember { mutableStateOf(false) }

    fun isHttpsUrl(raw: String): Boolean {
        val url = runCatching { URL(raw.trim()) }.getOrNull() ?: return false
        return url.protocol == "https" && !url.host.isNullOrBlank()
    }

    fun normalizedEndpoint(raw: String, fallback: String): String {
        val clean = raw.trim()
        return if (isHttpsUrl(clean)) AiModelCatalog.chatUrlFor(clean) else fallback
    }

    val visionEffectiveRaw = visionEndpoint.trim().ifEmpty {
        if (textBackend == AiTextBackend.PROVIDER) endpoint.trim() else ""
    }
    val visionUsingTextProvider = visionEndpoint.trim().isEmpty() && textBackend == AiTextBackend.PROVIDER
    val visionNeedsOwnKey = !visionUsingTextProvider && visionEffectiveRaw.isNotEmpty()
    val visionSavedKeyWorks = if (visionUsingTextProvider || visionEffectiveRaw.equals(endpoint.trim(), ignoreCase = true)) {
        settings.hasKey || settings.hasVisionKey
    } else {
        settings.hasVisionKey
    }

    fun requestModelsFor(
        rawEndpoint: String,
        key: String?,
        useVisionKey: Boolean,
        savedKeyWorks: Boolean,
        missingKeyMessage: String,
    ) {
        val chatEndpoint = AiModelCatalog.chatUrlFor(rawEndpoint)
        val url = runCatching { URL(chatEndpoint) }.getOrNull()
        if (url == null || url.protocol != "https" || url.host.isNullOrBlank()) {
            localError = "Enter a valid https:// endpoint URL first."
            return
        }
        if (key.isNullOrBlank() && !savedKeyWorks) {
            localError = missingKeyMessage
            return
        }
        localError = null
        onLoadModels?.invoke(chatEndpoint, key?.takeIf { it.isNotBlank() }, useVisionKey)
    }

    fun buildSettings(): AiSettings = settings.copy(
        textBackend = textBackend,
        endpoint = if (textBackend == AiTextBackend.PROVIDER) normalizedEndpoint(endpoint, settings.endpoint) else settings.endpoint,
        model = if (textBackend == AiTextBackend.PROVIDER) model.trim() else settings.model,
        reasoningLevel = reasoningLevel,
        localModel = localModel.trim(),
        visionEndpoint = if (visionEndpoint.trim().isEmpty()) "" else normalizedEndpoint(visionEndpoint, settings.visionEndpoint),
        visionModel = visionModel.trim(),
    )

    fun validate(): String? {
        if (textBackend == AiTextBackend.PROVIDER) {
            if (!isHttpsUrl(endpoint)) return "Enter a valid https:// endpoint URL."
            if (model.trim().isEmpty()) return "Enter or pick a model name."
        } else {
            val picked = localModel.trim()
            if (picked.isEmpty()) return "Download or pick a local model for text fixes first."
            if (!LocalModelHub.hasModel(picked)) return "The picked local model is not on this phone. Download it again."
        }
        if (visionEndpoint.trim().isNotEmpty() && !isHttpsUrl(visionEndpoint)) {
            return "Enter a valid https:// URL for the photo provider, or leave it blank to use the text provider."
        }
        if (textBackend == AiTextBackend.LOCAL && visionEndpoint.trim().isEmpty() && visionModel.trim().isNotEmpty()) {
            return "Enter the photo provider endpoint URL, or clear the vision model name."
        }
        val cleanVision = visionModel.trim()
        if (cleanVision.isNotEmpty()) {
            val info = models.firstOrNull { it.id.equals(cleanVision, ignoreCase = true) }
            if (AiModelCatalog.supportsImages(cleanVision, info) == false) {
                return "The photo description model is listed as text only. Pick a vision model, or leave it blank to use the text model."
            }
        }
        return null
    }

    // Load the live model list for the saved provider when the dialog opens.
    LaunchedEffect(Unit) {
        if (onLoadModels != null && settings.hasKey &&
            settings.textBackend == AiTextBackend.PROVIDER && !modelsLoading
        ) {
            val current = AiModelCatalog.chatUrlFor(endpoint)
            if (models.isEmpty() || !modelsEndpoint.equals(current, ignoreCase = true)) {
                requestModelsFor(
                    endpoint,
                    apiKey.trim().takeIf { it.isNotEmpty() },
                    false,
                    true,
                    "Paste your API key first so PDFixer can load the model list.",
                )
            }
        }
    }

    val modelsMatchTextEndpoint = textBackend == AiTextBackend.PROVIDER && models.isNotEmpty() &&
        modelsEndpoint.equals(AiModelCatalog.chatUrlFor(endpoint), ignoreCase = true)
    val filteredModels = remember(models, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            models
        } else {
            models.filter { info ->
                info.id.lowercase().contains(q) || info.name.lowercase().contains(q)
            }
        }
    }
    val selectedInfo = models.firstOrNull { it.id.equals(model.trim(), ignoreCase = true) }
    val modelsMatchVisionEndpoint = visionEffectiveRaw.isNotEmpty() && models.isNotEmpty() &&
        modelsEndpoint.equals(AiModelCatalog.chatUrlFor(visionEffectiveRaw), ignoreCase = true)
    val filteredVisionModels = remember(models, visionQuery, modelsMatchVisionEndpoint) {
        val visible = if (modelsMatchVisionEndpoint) {
            models.filter { info -> AiModelCatalog.supportsImages(info.id, info) != false }
        } else {
            emptyList()
        }
        val q = visionQuery.trim().lowercase()
        if (q.isEmpty()) visible else visible.filter { info ->
            info.id.lowercase().contains(q) || info.name.lowercase().contains(q)
        }
    }
    val visionInfo = models.firstOrNull { it.id.equals(visionModel.trim(), ignoreCase = true) }
    val selectedLocal = hub.models.firstOrNull { it.fileName == localModel.trim() }

    AppDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("AI settings (optional)")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        confirmButton = {
            Button(
                onClick = {
                    val error = validate()
                    localError = error
                    if (error == null) {
                        onSave(
                            buildSettings(),
                            apiKey.takeIf { it.isNotBlank() },
                            false,
                            visionKey.takeIf { it.isNotBlank() },
                            false,
                        )
                        onDismiss()
                    }
                },
            ) {
                Text("Save")
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Use your own AI key or a local GGUF model for text fixes. Photo descriptions use a provider API, and can use a different provider and key. Nothing is sent until you tap Fix with AI or describe photos.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text(
                text = "Text fixes",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = textBackend == AiTextBackend.PROVIDER,
                    onClick = {
                        textBackend = AiTextBackend.PROVIDER
                        localError = null
                        onClearTest()
                    },
                    label = { Text("Provider API") },
                )
                FilterChip(
                    selected = textBackend == AiTextBackend.LOCAL,
                    onClick = {
                        textBackend = AiTextBackend.LOCAL
                        localError = null
                        onClearTest()
                        LocalModelHub.refresh()
                    },
                    label = { Text("Local GGUF (this phone)") },
                )
            }

            if (textBackend == AiTextBackend.PROVIDER) {
                Text(
                    text = "Choose a provider",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (preset in AiSettings.PROVIDERS) {
                        val selected = endpoint.trim().equals(preset.endpoint, ignoreCase = true)
                        FilterChip(
                            selected = selected,
                            onClick = {
                                endpoint = preset.endpoint
                                model = preset.model
                                query = ""
                                localError = null
                                onClearTest()
                                val typedKey = apiKey.trim().takeIf { it.isNotEmpty() }
                                val savedKeyWorks = settings.hasKey &&
                                    settings.endpoint.trim().equals(preset.endpoint, ignoreCase = true)
                                if (typedKey != null || savedKeyWorks) {
                                    requestModelsFor(
                                        preset.endpoint,
                                        typedKey,
                                        false,
                                        savedKeyWorks,
                                        "Paste your API key first so PDFixer can load the model list.",
                                    )
                                }
                            },
                            label = { Text(preset.name) },
                        )
                    }
                }
                Text(
                    text = "Any other OpenAI-compatible provider works too: type its endpoint below.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = {
                        endpoint = it
                        localError = null
                        onClearTest()
                    },
                    label = { Text("Endpoint URL (https)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it; localError = null },
                    label = { Text(if (settings.hasKey) "New API key (optional)" else "API key") },
                    placeholder = { Text(if (settings.hasKey) "A key is saved already" else "Paste your key") },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showKey) "Hide key" else "Show key",
                            )
                        }
                    },
                    supportingText = {
                        Text(
                            when {
                                apiKey.isNotEmpty() -> "Hidden by default. Leave this blank to keep the saved key."
                                settings.hasKey -> "A key is saved safely. Type a new one only to replace it."
                                else -> "Needed only for AI buttons. Offline fixes never need a key."
                            },
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    text = "Model",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it; localError = null; onClearTest() },
                    label = { Text("Model name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (model.isNotBlank()) {
                    val contextLabel = AiModelCatalog.formatTokens(
                        selectedInfo?.contextTokens ?: AiModelCatalog.estimateContextTokens(model),
                    )
                    val outputLabel = AiModelCatalog.formatTokens(
                        selectedInfo?.maxOutputTokens ?: AiModelCatalog.estimateMaxOutputTokens(model),
                    )
                    val chunkChars = AiModelCatalog.maxFixChunkChars(
                        model = model,
                        contextTokens = selectedInfo?.contextTokens,
                        maxOutputTokens = selectedInfo?.maxOutputTokens,
                    )
                    val source = if (selectedInfo != null) "from the provider" else "estimated"
                    Text(
                        text = "Context $contextLabel · output $outputLabel ($source). Text fixes send up to ${formatNumber(chunkChars)} characters in one request.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (onLoadModels != null) {
                    OutlinedButton(
                        onClick = {
                            requestModelsFor(
                                endpoint,
                                apiKey.trim().takeIf { it.isNotEmpty() },
                                false,
                                settings.hasKey,
                                "Paste your API key first so PDFixer can load the model list.",
                            )
                        },
                        enabled = !modelsLoading,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (modelsLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Loading models…")
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Load models")
                        }
                    }
                }
                modelsError?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (modelsMatchTextEndpoint && selectedInfo == null && model.isNotBlank() && !modelsLoading) {
                    Text(
                        text = "The loaded list does not include \"${model.trim()}\". Pick a model below or load the list again.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (modelsMatchTextEndpoint) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Search models (${models.size} loaded)") },
                        placeholder = { Text("For example: gpt-5, claude, gemini, vision") },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Clear model search")
                                }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "${filteredModels.size} of ${models.size} models" +
                            if (query.isBlank()) " · tap one to pick it" else " match \"${query.trim()}\"",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ModelPicker(
                        models = filteredModels,
                        selectedId = model,
                        emptyText = "No model matches \"${query.trim()}\". Try another word.",
                        maxHeightDp = 230,
                        onPick = {
                            model = it
                            localError = null
                            onClearTest()
                        },
                    )
                } else if (models.isNotEmpty() && !modelsLoading) {
                    Text(
                        text = "The loaded model list belongs to a different endpoint. Tap Load models to refresh it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Psychology,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (selectedLocal != null) {
                                    "Local model: ${selectedLocal.displayName}"
                                } else if (localModel.isNotBlank()) {
                                    "Local model: $localModel"
                                } else {
                                    "No local model picked yet"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (selectedLocal != null) {
                                    "${LocalModelCatalog.formatBytes(selectedLocal.sizeBytes)} · runs on this phone"
                                } else {
                                    "GGUF models run on this phone and need no API key."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        LocalModelHub.refresh()
                        showLocalModels = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (localModel.isBlank()) "Download or pick a local model" else "Manage local models")
                }
                Text(
                    text = "Text fixes run on this phone with the GGUF model you pick. Models download from HuggingFace or Ollama and stay in app storage. Photo descriptions still use the photo provider below.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                hub.download?.let { download ->
                    val fraction = download.fraction
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Downloading ${download.label} · " +
                                if (download.totalBytes > 0) {
                                    "${LocalModelCatalog.formatBytes(download.bytes)} of ${LocalModelCatalog.formatBytes(download.totalBytes)}"
                                } else {
                                    LocalModelCatalog.formatBytes(download.bytes)
                                },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (fraction != null) {
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        TextButton(onClick = LocalModelHub::cancelDownload) { Text("Cancel download") }
                    }
                }
                hub.downloadError?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
            Text(
                text = "Reasoning level",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Lower levels stop a reasoning model from spending its whole reply on thinking before it writes an answer. The answer text stays the same.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (level in AiReasoningLevel.entries) {
                    FilterChip(
                        selected = reasoningLevel == level,
                        onClick = {
                            reasoningLevel = level
                            localError = null
                            onClearTest()
                        },
                        label = { Text(level.label) },
                    )
                }
            }
            val reasoningNotes = buildList {
                if (textBackend == AiTextBackend.PROVIDER) {
                    val info = selectedInfo
                    if (info != null) {
                        if (info.supportedEfforts?.isNotEmpty() == true) {
                            add("Efforts this model accepts: ${info.supportedEfforts.joinToString(", ")}.")
                        }
                        if (info.reasoningMandatory == true) {
                            if (AiModelCatalog.reasoningFixed(info)) {
                                add("This model always thinks and does not accept a reasoning level. Pick another model to control it.")
                            } else {
                                add("This model always thinks. Off and Low use its lowest allowed level.")
                            }
                        } else if (info.supportsReasoningMaxTokens == true && info.supportedEfforts.isNullOrEmpty()) {
                            add("Off turns thinking off. Low, Medium, and High limit thinking to 512, 2,048, and 8,192 tokens.")
                        }
                    }
                } else {
                    add("Used for provider models, including photo descriptions. Local models do not use this setting.")
                }
            }
            for (note in reasoningNotes) {
                Text(
                    text = note,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
            Text(
                text = "Photo description model (vision)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Photo descriptions always use a provider API. Leave the endpoint blank to use the text provider, or enter a different provider to send page images there.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = visionEndpoint,
                onValueChange = {
                    visionEndpoint = it
                    localError = null
                    onClearTest()
                },
                label = { Text("Photo provider endpoint URL (optional)") },
                placeholder = {
                    Text(
                        if (textBackend == AiTextBackend.PROVIDER) {
                            "Same as text: ${endpoint.trim().ifEmpty { AiSettings.DEFAULT_ENDPOINT }}"
                        } else {
                            "For example: ${AiSettings.OPENROUTER_ENDPOINT}"
                        },
                    )
                },
                singleLine = true,
                trailingIcon = {
                    if (visionEndpoint.isNotEmpty()) {
                        IconButton(onClick = {
                            visionEndpoint = ""
                            localError = null
                            onClearTest()
                        }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Use the text provider for photos")
                        }
                    }
                },
                supportingText = {
                    Text(
                        when {
                            visionUsingTextProvider -> "Photos use the text provider above."
                            visionEndpoint.trim().isEmpty() && textBackend == AiTextBackend.LOCAL ->
                                "Required for photos. Text stays local and photos go to this provider."
                            else -> "Photos go to ${normalizedEndpoint(visionEndpoint, visionEndpoint.trim())}."
                        },
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            )
            if (visionNeedsOwnKey) {
                OutlinedTextField(
                    value = visionKey,
                    onValueChange = { visionKey = it; localError = null },
                    label = {
                        Text(if (settings.hasVisionKey) "New photo provider API key (optional)" else "Photo provider API key")
                    },
                    placeholder = {
                        Text(if (settings.hasVisionKey) "A key is saved already" else "Paste the photo provider key")
                    },
                    singleLine = true,
                    visualTransformation = if (showVisionKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showVisionKey = !showVisionKey }) {
                            Icon(
                                imageVector = if (showVisionKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showVisionKey) "Hide photo provider key" else "Show photo provider key",
                            )
                        }
                    },
                    supportingText = {
                        Text(
                            when {
                                visionKey.isNotEmpty() -> "Hidden by default. Leave this blank to keep the saved photo key."
                                settings.hasVisionKey -> "A photo provider key is saved safely. Type a new one only to replace it."
                                else -> "Photo descriptions need a key for this provider."
                            },
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (textBackend == AiTextBackend.PROVIDER) {
                Text(
                    text = "Photos use the text API key above.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = visionModel,
                onValueChange = { visionModel = it; localError = null },
                label = { Text("Vision model name") },
                placeholder = {
                    Text(
                        if (textBackend == AiTextBackend.PROVIDER) {
                            "Same as text model (${model.trim().ifEmpty { AiSettings.DEFAULT_MODEL }})"
                        } else {
                            "For example: a vision model from your photo provider"
                        },
                    )
                },
                singleLine = true,
                trailingIcon = {
                    if (visionModel.isNotEmpty()) {
                        IconButton(onClick = { visionModel = ""; visionQuery = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Use the text model for photos")
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            if (visionModel.isNotBlank()) {
                val supports = AiModelCatalog.supportsImages(visionModel.trim(), visionInfo)
                Text(
                    text = when (supports) {
                        true -> "This model reads page images."
                        false -> "This model is listed as text only. Pick a vision model so it can see the page."
                        null -> "Make sure this model can read images. Vision models can see the page picture."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (supports == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onLoadModels != null && visionEffectiveRaw.isNotEmpty()) {
                OutlinedButton(
                    onClick = {
                        requestModelsFor(
                            visionEffectiveRaw,
                            visionKey.trim().takeIf { it.isNotEmpty() },
                            true,
                            visionSavedKeyWorks,
                            if (visionNeedsOwnKey) {
                                "Paste the photo provider API key first so PDFixer can load its model list."
                            } else {
                                "Paste your API key first so PDFixer can load the model list."
                            },
                        )
                    },
                    enabled = !modelsLoading,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (modelsLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Loading models…")
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Load models for the photo provider")
                    }
                }
            }
            if (modelsMatchVisionEndpoint) {
                OutlinedTextField(
                    value = visionQuery,
                    onValueChange = { visionQuery = it },
                    label = { Text("Search vision models (${filteredVisionModels.size} of ${models.size})") },
                    placeholder = { Text("For example: gpt-4o, claude, gemini, llava") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (visionQuery.isNotEmpty()) {
                            IconButton(onClick = { visionQuery = "" }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear vision model search")
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (filteredVisionModels.isEmpty()) {
                    Text(
                        text = "No vision model matches \"${visionQuery.trim()}\". Try another word.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    ModelPicker(
                        models = filteredVisionModels,
                        selectedId = visionModel,
                        emptyText = "No vision model matches \"${visionQuery.trim()}\".",
                        maxHeightDp = 170,
                        onPick = {
                            visionModel = it
                            localError = null
                        },
                    )
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(14.dp),
            ) {
                Row(modifier = Modifier.padding(10.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            text = when {
                                settings.hasKey && settings.hasVisionKey -> "Keys saved on this device"
                                settings.hasKey || settings.hasVisionKey -> "A key is saved on this device"
                                else -> "No key saved yet"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = "Keys are encrypted with Android Keystore and are never logged. Requests go straight to the endpoint you set. Local models stay on this phone. Only the text or page images shown on each AI button go to that provider, not to PDFixer.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }

            if (onTest != null) {
                val testingTextProvider = textBackend == AiTextBackend.PROVIDER
                OutlinedButton(
                    onClick = {
                        if (testingTextProvider) {
                            val url = runCatching { URL(endpoint.trim()) }.getOrNull()
                            when {
                                url == null || url.protocol != "https" || url.host.isNullOrBlank() ->
                                    localError = "Enter a valid https:// endpoint URL first."
                                model.trim().isEmpty() ->
                                    localError = "Enter or pick a model name first."
                                apiKey.isBlank() && !settings.hasKey ->
                                    localError = "Paste your API key first."
                                else -> {
                                    localError = null
                                    onTest(
                                        AiModelCatalog.chatUrlFor(endpoint),
                                        model.trim(),
                                        apiKey.takeIf { it.isNotBlank() },
                                        reasoningLevel,
                                        false,
                                    )
                                }
                            }
                        } else {
                            val effectiveEndpoint = visionEndpoint.trim().ifEmpty {
                                if (textBackend == AiTextBackend.PROVIDER) endpoint.trim() else ""
                            }
                            val effectiveModel = visionModel.trim().ifEmpty {
                                if (textBackend == AiTextBackend.PROVIDER) model.trim() else ""
                            }
                            val url = runCatching { URL(effectiveEndpoint) }.getOrNull()
                            when {
                                url == null || url.protocol != "https" || url.host.isNullOrBlank() ->
                                    localError = "Enter a valid https:// endpoint for the photo provider first."
                                effectiveModel.isEmpty() ->
                                    localError = "Enter a vision model name first."
                                visionKey.isBlank() && !visionSavedKeyWorks ->
                                    localError = "Paste the photo provider API key first."
                                else -> {
                                    localError = null
                                    onTest(
                                        AiModelCatalog.chatUrlFor(effectiveEndpoint),
                                        effectiveModel,
                                        visionKey.takeIf { it.isNotBlank() },
                                        reasoningLevel,
                                        true,
                                    )
                                }
                            }
                        }
                    },
                    enabled = !testing,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (testing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Testing connection…")
                    } else {
                        Text(if (testingTextProvider) "Test connection" else "Test photo provider connection")
                    }
                }
                testStatus?.let { status ->
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (status.startsWith("Connection works")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }
            }
            localError?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (settings.hasKey) {
                TextButton(
                    onClick = {
                        onSave(buildSettings(), null, true, null, false)
                        onDismiss()
                    },
                ) {
                    Text("Remove saved text key", color = MaterialTheme.colorScheme.error)
                }
            }
            if (settings.hasVisionKey) {
                TextButton(
                    onClick = {
                        onSave(buildSettings(), null, false, null, true)
                        onDismiss()
                    },
                ) {
                    Text("Remove saved photo provider key", color = MaterialTheme.colorScheme.error)
                }
            }
            Spacer(Modifier.size(4.dp))
        }
    }

    if (showLocalModels) {
        LocalModelsDialog(
            activeModel = localModel.trim(),
            onSelect = {
                localModel = it
                localError = null
            },
            onDismiss = { showLocalModels = false },
        )
    }
}

@Composable
private fun ModelPicker(
    models: List<AiModelInfo>,
    selectedId: String,
    emptyText: String,
    maxHeightDp: Int,
    onPick: (String) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (models.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = emptyText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = maxHeightDp.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                items(models, key = { it.id }) { info ->
                    ModelRow(
                        info = info,
                        selected = info.id.equals(selectedId.trim(), ignoreCase = true),
                        onClick = { onPick(info.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelRow(
    info: AiModelInfo,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = info.id,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (info.name.isNotBlank() && info.name != info.id) {
                Text(
                    text = info.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val context = AiModelCatalog.formatTokens(info.contextTokens)
            val tags = buildList {
                if (context != null) add("$context context")
                when (info.supportsImage) {
                    true -> add("Reads images")
                    false -> add("Text only")
                    null -> Unit
                }
            }
            if (tags.isNotEmpty()) {
                Text(
                    text = tags.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (selected) {
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "Selected model",
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

private fun formatNumber(value: Int): String {
    val digits = value.toString()
    val out = StringBuilder()
    for ((position, char) in digits.withIndex()) {
        if (position > 0 && (digits.length - position) % 3 == 0) out.append(',')
        out.append(char)
    }
    return out.toString()
}
