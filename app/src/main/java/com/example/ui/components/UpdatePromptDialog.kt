package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.update.AppUpdateManager
import com.example.update.UpdateStatus
import kotlinx.coroutines.launch

@Composable
fun InAppUpdateDialogHost() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by AppUpdateManager.status.collectAsStateWithLifecycle()

    when (val state = status) {
        is UpdateStatus.Available -> {
            val info = state.info
            AlertDialog(
                onDismissRequest = { AppUpdateManager.dismissPrompt() },
                icon = {
                    Icon(
                        imageVector = Icons.Filled.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp)
                    )
                },
                title = {
                    Text(
                        text = "Update Available (v${info.version})",
                        fontWeight = FontWeight.SemiBold
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Installed: v${BuildConfig.VERSION_NAME}  →  New: v${info.version}" +
                                if (info.sizeLabel.isNotBlank()) " (${info.sizeLabel})" else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = info.releaseNotes,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            scope.launch {
                                AppUpdateManager.downloadAndInstall(context, info)
                            }
                        }
                    ) {
                        Text("Update Now")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { AppUpdateManager.dismissPrompt() }) {
                        Text("Later")
                    }
                }
            )
        }

        is UpdateStatus.Downloading -> {
            val percent = (state.progress * 100).toInt().coerceIn(0, 100)
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Downloading v${state.info.version}...") },
                text = {
                    Column {
                        LinearProgressIndicator(
                            progress = { state.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Verifying & preparing installer",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "$percent%",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                },
                confirmButton = {}
            )
        }

        is UpdateStatus.ReadyToInstall -> {
            AlertDialog(
                onDismissRequest = { AppUpdateManager.dismissPrompt() },
                title = { Text("Ready to Install v${state.info.version}") },
                text = {
                    Text(
                        text = if (state.needsPermission) {
                            "Allow 'Install unknown apps' for WhatChat in Settings, then tap Install Update."
                        } else {
                            "Update downloaded and verified. Tap Install Update to finish."
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            AppUpdateManager.launchInstaller(context, state.info, state.apkFile)
                        }
                    ) {
                        Text("Install Update")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { AppUpdateManager.dismissPrompt() }) {
                        Text("Close")
                    }
                }
            )
        }

        is UpdateStatus.Error -> {
            AlertDialog(
                onDismissRequest = { AppUpdateManager.dismissPrompt() },
                title = { Text("Update Error") },
                text = {
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                confirmButton = {
                    val info = state.info
                    if (info != null) {
                        Button(
                            onClick = {
                                scope.launch {
                                    AppUpdateManager.downloadAndInstall(context, info)
                                }
                            }
                        ) {
                            Text("Retry")
                        }
                    } else {
                        TextButton(onClick = { AppUpdateManager.dismissPrompt() }) {
                            Text("OK")
                        }
                    }
                },
                dismissButton = if (state.info != null) {
                    {
                        TextButton(onClick = { AppUpdateManager.dismissPrompt() }) {
                            Text("Cancel")
                        }
                    }
                } else null
            )
        }

        UpdateStatus.Idle, UpdateStatus.Checking, UpdateStatus.UpToDate -> Unit
    }
}
