package com.pdfixer.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
@Composable
fun AiSettingsDialog(
    settings: AiSettings,
    onDismiss: () -> Unit,
    onSave: (endpoint: String, model: String, apiKey: String?, removeKey: Boolean) -> Unit,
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip(
                        onClick = {
                            endpoint = AiSettings.DEFAULT_ENDPOINT
                            model = AiSettings.DEFAULT_MODEL
                            localError = null
                        },
                        label = { Text("OpenAI preset") },
                    )
                    AssistChip(
                        onClick = {
                            endpoint = AiSettings.OPENROUTER_ENDPOINT
                            model = AiSettings.OPENROUTER_MODEL
                            localError = null
                        },
                        label = { Text("OpenRouter preset") },
                    )
                }
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it; localError = null },
                    label = { Text("Endpoint URL (https)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it; localError = null },
                    label = { Text("Model name") },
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
