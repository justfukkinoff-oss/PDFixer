package com.pdfixer.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.pdfixer.app.domain.model.AiSettings
import java.net.URL

/**
 * Optional BYOK settings. The key typed here stays in local Compose state only
 * until Save. The ViewModel encrypts it with Android Keystore and never puts it
 * into the UI state or a draft file.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiSettingsDialog(
    settings: AiSettings,
    onDismiss: () -> Unit,
    onSave: (endpoint: String, model: String, apiKey: String?, removeKey: Boolean) -> Unit,
    testing: Boolean = false,
    testStatus: String? = null,
    onTest: ((endpoint: String, model: String, apiKey: String?) -> Unit)? = null,
    onClearTest: () -> Unit = {},
    models: List<String> = emptyList(),
    fetchingModels: Boolean = false,
    modelsStatus: String? = null,
    onFetchModels: ((endpoint: String, apiKey: String?) -> Unit)? = null,
    onClearModels: () -> Unit = {},
) {
    var endpoint by remember { mutableStateOf(settings.endpoint) }
    var model by remember { mutableStateOf(settings.model) }
    var apiKey by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("AI settings (optional)")
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Use your own AI key for harder instructions or hard-to-read pages. Offline fixes always come first. Nothing is sent until you tap an AI button, and every AI change needs your approval in a before/after preview.",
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
                        val selected = endpoint.trim().equals(preset.endpoint, ignoreCase = true) &&
                            model.trim() == preset.model
                        FilterChip(
                            selected = selected,
                            onClick = {
                                endpoint = preset.endpoint
                                model = preset.model
                                localError = null
                                onClearTest()
                            },
                            label = { Text(preset.name) },
                        )
                    }
                }
                Text(
                    text = "Any other OpenAI-compatible provider works too: type its endpoint and model below.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it; localError = null; onClearTest(); onClearModels() },
                    label = { Text("Endpoint URL (https)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it; localError = null; onClearTest() },
                    label = { Text("Model name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (onFetchModels != null) {
                    OutlinedButton(
                        onClick = {
                            val cleanEndpoint = endpoint.trim()
                            val url = runCatching { URL(cleanEndpoint) }.getOrNull()
                            localError = when {
                                url == null || url.protocol != "https" || url.host.isNullOrBlank() ->
                                    "Enter a valid https:// endpoint URL first."
                                else -> null
                            }
                            if (localError == null) {
                                onClearModels()
                                onFetchModels(cleanEndpoint, apiKey.takeIf { it.isNotBlank() })
                            }
                        },
                        enabled = !fetchingModels,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (fetchingModels) "Loading models…" else "Fetch model list")
                    }
                    if (fetchingModels) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Asking the provider for its models…",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    modelsStatus?.let { status ->
                        Text(
                            text = status,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (models.isNotEmpty()) {
                        var modelSearch by remember(models) { mutableStateOf("") }
                        OutlinedTextField(
                            value = modelSearch,
                            onValueChange = { modelSearch = it },
                            label = { Text("Search models") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val shownModels = remember(models, modelSearch) {
                            if (modelSearch.isBlank()) {
                                models
                            } else {
                                models.filter { it.contains(modelSearch.trim(), ignoreCase = true) }
                            }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            if (shownModels.isEmpty()) {
                                Text(
                                    text = "No models match that search.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            for (name in shownModels.take(60)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            model = name
                                            localError = null
                                            onClearTest()
                                        }
                                        .padding(horizontal = 4.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(name, style = MaterialTheme.typography.bodyMedium)
                                    Spacer(Modifier.weight(1f))
                                    if (model.trim() == name) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "Selected",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                HorizontalDivider()
                            }
                            if (shownModels.size > 60) {
                                Text(
                                    text = "…and ${shownModels.size - 60} more. Type more of the name to narrow the list.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                            }
                        }
                    }
                }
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
                                text = "Keys are encrypted with Android Keystore and are never logged. Requests go straight to the endpoint above. Text and page images you choose to send go to that AI provider, not to PDFixer.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }
                if (onTest != null) {
                    OutlinedButton(
                        onClick = {
                            val cleanEndpoint = endpoint.trim()
                            val cleanModel = model.trim()
                            val url = runCatching { URL(cleanEndpoint) }.getOrNull()
                            localError = when {
                                url == null || url.protocol != "https" || url.host.isNullOrBlank() ->
                                    "Enter a valid https:// endpoint URL."
                                cleanModel.isEmpty() -> "Enter a model name."
                                apiKey.isBlank() && !settings.hasKey -> "Paste your API key first."
                                else -> null
                            }
                            if (localError == null) {
                                onTest(cleanEndpoint, cleanModel, apiKey.takeIf { it.isNotBlank() })
                            }
                        },
                        enabled = !testing,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (testing) "Testing connection…" else "Test connection")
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
                    Text(text = error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (settings.hasKey) {
                    TextButton(
                        onClick = {
                            onSave(settings.endpoint, settings.model, null, true)
                            onDismiss()
                        },
                    ) {
                        Text("Remove saved key", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanEndpoint = endpoint.trim()
                    val cleanModel = model.trim()
                    val url = runCatching { URL(cleanEndpoint) }.getOrNull()
                    localError = when {
                        url == null || url.protocol != "https" || url.host.isNullOrBlank() ->
                            "Enter a valid https:// endpoint URL."
                        cleanModel.isEmpty() -> "Enter a model name."
                        else -> null
                    }
                    if (localError == null) {
                        onSave(cleanEndpoint, cleanModel, apiKey.takeIf { it.isNotBlank() }, false)
                        onDismiss()
                    }
                },
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
