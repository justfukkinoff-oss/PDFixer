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
import androidx.compose.material.icons.rounded.Lock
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.pdfixer.app.domain.model.AiSettings
import com.pdfixer.app.engine.ai.AiModelCatalog
import java.net.URL

/**
 * Optional BYOK settings. The key typed here stays in local Compose state only
 * until Save. The ViewModel encrypts it with Android Keystore and never puts it
 * into the UI state or a draft file.
 *
 * The user can load the provider's live model list and search it, so no model
 * name has to be typed from memory. The dialog is an in-window overlay with safe
 * insets, so Save and Cancel stay above the navigation bar.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiSettingsDialog(
    settings: AiSettings,
    onDismiss: () -> Unit,
    onSave: (endpoint: String, model: String, visionModel: String, apiKey: String?, removeKey: Boolean) -> Unit,
    models: List<AiModelInfo> = emptyList(),
    modelsLoading: Boolean = false,
    modelsError: String? = null,
    modelsEndpoint: String = "",
    onLoadModels: ((endpoint: String, apiKey: String?) -> Unit)? = null,
    testing: Boolean = false,
    testStatus: String? = null,
    onTest: ((endpoint: String, model: String, apiKey: String?) -> Unit)? = null,
    onClearTest: () -> Unit = {},
) {
    var endpoint by remember { mutableStateOf(settings.endpoint) }
    var model by remember { mutableStateOf(settings.model) }
    var visionModel by remember { mutableStateOf(settings.visionModel) }
    var apiKey by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var visionQuery by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }

    fun requestModels(endpointText: String, key: String?) {
        val chatEndpoint = AiModelCatalog.chatUrlFor(endpointText)
        val url = runCatching { URL(chatEndpoint) }.getOrNull()
        if (url == null || url.protocol != "https" || url.host.isNullOrBlank()) {
            localError = "Enter a valid https:// endpoint URL first."
            return
        }
        if (key.isNullOrBlank() && !settings.hasKey) {
            localError = "Paste your API key first so PDFixer can load the model list."
            return
        }
        localError = null
        onLoadModels?.invoke(chatEndpoint, key?.takeIf { it.isNotBlank() })
    }

    fun validate(): String? {
        val cleanEndpoint = endpoint.trim()
        val cleanModel = model.trim()
        val cleanVision = visionModel.trim()
        val url = runCatching { URL(cleanEndpoint) }.getOrNull()
        if (url == null || url.protocol != "https" || url.host.isNullOrBlank()) {
            return "Enter a valid https:// endpoint URL."
        }
        if (cleanModel.isEmpty()) return "Enter or pick a model name."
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
        if (onLoadModels != null && settings.hasKey && !modelsLoading) {
            val current = AiModelCatalog.chatUrlFor(endpoint)
            if (models.isEmpty() || !modelsEndpoint.equals(current, ignoreCase = true)) {
                requestModels(endpoint, apiKey.trim().takeIf { it.isNotEmpty() })
            }
        }
    }

    val modelsMatchEndpoint = models.isNotEmpty() &&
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
    val selectedInfo = remember(models, model) {
        models.firstOrNull { it.id.equals(model.trim(), ignoreCase = true) }
    }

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
                            AiModelCatalog.chatUrlFor(endpoint),
                            model.trim(),
                            visionModel.trim(),
                            apiKey.takeIf { it.isNotBlank() },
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
                text = "Use your own AI key. Nothing is sent until you tap Fix with AI or describe photos. Pick a model for text fixes and, if you want, a separate vision model for photo descriptions.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Choose a provider",
                style = MaterialTheme.typography.titleSmall,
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
                            visionModel = ""
                            query = ""
                            visionQuery = ""
                            localError = null
                            onClearTest()
                            val typedKey = apiKey.trim().takeIf { it.isNotEmpty() }
                            val savedKeyWorks = settings.hasKey &&
                                settings.endpoint.trim().equals(preset.endpoint, ignoreCase = true)
                            if (typedKey != null || savedKeyWorks) {
                                requestModels(preset.endpoint, typedKey)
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
                style = MaterialTheme.typography.titleSmall,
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
                        requestModels(endpoint, apiKey.trim().takeIf { it.isNotEmpty() })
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
            if (modelsMatchEndpoint && selectedInfo == null && model.isNotBlank() && !modelsLoading) {
                Text(
                    text = "The loaded list does not include \"${model.trim()}\". Pick a model below or load the list again.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (modelsMatchEndpoint) {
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
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (filteredModels.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "No model matches \"${query.trim()}\". Try another word.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 230.dp),
                            contentPadding = PaddingValues(vertical = 4.dp),
                        ) {
                            items(filteredModels, key = { it.id }) { info ->
                                ModelRow(
                                    info = info,
                                    selected = info.id.equals(model.trim(), ignoreCase = true),
                                    onClick = {
                                        model = info.id
                                        localError = null
                                        onClearTest()
                                    },
                                )
                            }
                        }
                    }
                }
            } else if (models.isNotEmpty() && !modelsLoading) {
                Text(
                    text = "The loaded model list belongs to a different endpoint. Tap Load models to refresh it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Text(
                text = "Photo description model (vision)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Used only for page images (photos, charts, diagrams). Text fixes keep using the model above. Leave this blank to use the same model for both.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = visionModel,
                onValueChange = { visionModel = it; localError = null },
                label = { Text("Vision model name") },
                placeholder = { Text("Same as text model (${model.trim().ifEmpty { AiSettings.DEFAULT_MODEL }})") },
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
            val visionInfo = remember(models, visionModel) {
                models.firstOrNull { it.id.equals(visionModel.trim(), ignoreCase = true) }
            }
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
            if (modelsMatchEndpoint) {
                val visionModels = remember(models) {
                    models.filter { info -> AiModelCatalog.supportsImages(info.id, info) != false }
                }
                val filteredVision = remember(visionModels, visionQuery) {
                    val q = visionQuery.trim().lowercase()
                    if (q.isEmpty()) {
                        visionModels
                    } else {
                        visionModels.filter { info ->
                            info.id.lowercase().contains(q) || info.name.lowercase().contains(q)
                        }
                    }
                }
                if (visionModels.isNotEmpty()) {
                    OutlinedTextField(
                        value = visionQuery,
                        onValueChange = { visionQuery = it },
                        label = { Text("Search vision models (${visionModels.size})") },
                        placeholder = { Text("For example: gpt-4o, claude, gemini, llava") },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (filteredVision.isEmpty()) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "No vision model matches \"${visionQuery.trim()}\".",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth().heightIn(max = 170.dp),
                                contentPadding = PaddingValues(vertical = 4.dp),
                            ) {
                                items(filteredVision, key = { it.id }) { info ->
                                    ModelRow(
                                        info = info,
                                        selected = info.id.equals(visionModel.trim(), ignoreCase = true),
                                        onClick = {
                                            visionModel = info.id
                                            localError = null
                                        },
                                    )
                                }
                            }
                        }
                    }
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
                            text = if (settings.hasKey) "Key saved on this device" else "No key saved yet",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = "Keys are encrypted with Android Keystore and are never logged. Requests go straight to the endpoint above. Only the text or page images shown on each AI button go to that provider, not to PDFixer.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }

            if (onTest != null) {
                OutlinedButton(
                    onClick = {
                        val error = validate()
                        if (error == null && apiKey.isBlank() && !settings.hasKey) {
                            localError = "Paste your API key first."
                        } else {
                            localError = error
                            if (error == null) {
                                onTest(AiModelCatalog.chatUrlFor(endpoint), model.trim(), apiKey.takeIf { it.isNotBlank() })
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
                        Text("Test connection")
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
                        onSave(settings.endpoint, settings.model, settings.visionModel, null, true)
                        onDismiss()
                    },
                ) {
                    Text("Remove saved key", color = MaterialTheme.colorScheme.error)
                }
            }
            Spacer(Modifier.size(4.dp))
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
