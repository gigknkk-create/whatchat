package com.example.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.update.AppUpdateManager
import com.example.update.UpdateStatus
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.crypto.LocalIdentityState
import com.example.data.BlockedUser
import com.example.data.PublicProfile
import com.example.data.UserDevice
import com.example.data.UserPrivate
import com.example.data.isEffectivelyOnline
import com.example.notifications.SecureNotificationHelper
import com.example.ui.components.UserAvatar

@Composable
fun SettingsScreen(
    userPrivate: UserPrivate?,
    publicProfile: PublicProfile?,
    presenceNowMillis: Long,
    isBackgroundServiceRunning: Boolean,
    localIdentity: LocalIdentityState?,
    devices: List<UserDevice>,
    blockedUsers: List<BlockedUser>,
    onUpdateProfile: (displayName: String, status: String) -> Unit,
    onUpdateAvatar: (Uri) -> Unit,
    onUpdateSettings: (
        readReceipts: Boolean?,
        typingIndicators: Boolean?,
        lastSeen: Boolean?,
        notifications: Boolean?,
        messagePreview: Boolean?,
        callNotifications: Boolean?,
        themeMode: String?
    ) -> Unit,
    onEnsureBackgroundService: () -> Unit,
    onRotateSignedPreKey: () -> Unit,
    onReplenishPreKeys: () -> Unit,
    onUnblockUser: (String) -> Unit,
    onDeleteAllServerMessages: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val notificationHelper = remember(context) { SecureNotificationHelper(context) }
    var canFullScreen by remember(notificationHelper) {
        mutableStateOf(notificationHelper.canUseFullScreenIntent())
    }
    var isIgnoringBattery by remember(notificationHelper) {
        mutableStateOf(notificationHelper.isIgnoringBatteryOptimizations())
    }
    var canPostNotifs by remember(notificationHelper) {
        mutableStateOf(notificationHelper.canPostNotifications())
    }
    var channelBlocked by remember(notificationHelper) {
        mutableStateOf(notificationHelper.isMessageChannelBlocked())
    }
    var testNotifResult by remember { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycleOwner, notificationHelper) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canFullScreen = notificationHelper.canUseFullScreenIntent()
                isIgnoringBattery = notificationHelper.isIgnoringBatteryOptimizations()
                canPostNotifs = notificationHelper.canPostNotifications()
                channelBlocked = notificationHelper.isMessageChannelBlocked()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var showEditProfileDialog by remember { mutableStateOf(false) }

    val avatarPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onUpdateAvatar(uri)
    }

    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            onUpdateSettings(null, null, null, true, null, null, null)
        }
    }

    // Battery optimization exemption launcher (critical for MIUI/HyperOS background notifications)
    val batteryOptLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { /* Result handled silently — OS controls battery state */ }

    val pm = remember(context) { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }
    val isIgnoringBattery = remember(context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        } else true
    }

    var showDeleteMessagesDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 32.dp)
    ) {
        item {
            Text(
                text = stringResource(R.string.nav_settings),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        // Profile Row
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showEditProfileDialog = true }
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                UserAvatar(
                    displayName = publicProfile?.displayName ?: "Me",
                    avatarBase64 = publicProfile?.avatarBase64,
                    size = 58.dp,
                    online = publicProfile.isEffectivelyOnline(presenceNowMillis),
                    modifier = Modifier.clickable {
                        avatarPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                )
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = publicProfile?.displayName ?: "User",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "@${publicProfile?.username ?: userPrivate?.username ?: ""}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    val aboutText = publicProfile?.statusMessage
                    if (!aboutText.isNullOrBlank()) {
                        Text(
                            text = aboutText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = { showEditProfileDialog = true },
                    modifier = Modifier.testTag("edit_profile_button")
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = "Edit profile")
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        // Privacy Section
        item {
            SettingsSectionLabel("Privacy")
            SettingsToggleRow(
                title = "Read receipts",
                checked = userPrivate?.readReceiptsEnabled ?: true,
                onCheckedChange = { onUpdateSettings(it, null, null, null, null, null, null) }
            )
            SettingsToggleRow(
                title = "Typing indicators",
                checked = userPrivate?.typingIndicatorsEnabled ?: true,
                onCheckedChange = { onUpdateSettings(null, it, null, null, null, null, null) }
            )
            SettingsToggleRow(
                title = "Last seen",
                checked = userPrivate?.lastSeenVisible ?: true,
                onCheckedChange = { onUpdateSettings(null, null, it, null, null, null, null) }
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        // Notifications Section
        item {
            SettingsSectionLabel("Notifications")
            SettingsToggleRow(
                title = "Messages",
                checked = userPrivate?.notificationsEnabled ?: true,
                onCheckedChange = { enabled ->
                    if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    onUpdateSettings(null, null, null, enabled, null, null, null)
                }
            )
            SettingsToggleRow(
                title = "Lock screen previews",
                checked = userPrivate?.messagePreviewEnabled ?: false,
                onCheckedChange = { onUpdateSettings(null, null, null, null, it, null, null) }
            )
            SettingsToggleRow(
                title = "Calls",
                checked = userPrivate?.callNotificationsEnabled ?: true,
                onCheckedChange = { onUpdateSettings(null, null, null, null, null, it, null) }
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        if (!canPostNotifs && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            notificationHelper.openNotificationSettings()
                        }
                    }
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("System alert status", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = when {
                            !canPostNotifs -> "Permission denied · Tap to allow notifications"
                            channelBlocked -> "Message channel muted/blocked · Tap to open settings"
                            testNotifResult != null -> testNotifResult!!
                            else -> "Active · Tap Test to verify banner & sound"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (!canPostNotifs || channelBlocked) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                TextButton(
                    onClick = {
                        if (!canPostNotifs && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else if (channelBlocked) {
                            notificationHelper.openNotificationSettings()
                        } else {
                            val sent = notificationHelper.sendTestNotification()
                            testNotifResult = if (sent) {
                                "Test notification sent! Check status bar."
                            } else {
                                "Blocked by system settings."
                            }
                        }
                    }
                ) {
                    Text(
                        text = when {
                            !canPostNotifs -> "Allow"
                            channelBlocked -> "Fix"
                            else -> "Test"
                        }
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        // Background & Call Reliability
        item {
            SettingsSectionLabel("Background & calls")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Background protection", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = if (isBackgroundServiceRunning) "Active · Listening when app is closed"
                        else "Tap Start to receive calls when closed",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!isBackgroundServiceRunning) {
                    TextButton(
                        onClick = onEnsureBackgroundService,
                        modifier = Modifier.testTag("start_bg_service_button")
                    ) {
                        Text("Start")
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !canFullScreen) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                )
                            }
                        }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Lock-screen call display", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = "Allow incoming & instant calls over lock screen",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = "Allow",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        val launchedDirect = if (!isIgnoringBattery) {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                )
                            }.isSuccess
                        } else {
                            false
                        }
                        if (!launchedDirect) {
                            val openedList = runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                )
                            }.isSuccess
                            if (!openedList) {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                    )
                                }
                            }
                        }
                        isIgnoringBattery = notificationHelper.isIgnoringBatteryOptimizations()
                    }
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Battery usage", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = if (isIgnoringBattery) {
                            "Unrestricted · Reliable after reboot & instant calls"
                        } else {
                            "Optimized · Tap to allow unrestricted background access"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = if (isIgnoringBattery) "Manage" else "Allow",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        // Battery optimization prompt for MIUI/HyperOS/ColorOS background notifications
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !isIgnoringBattery) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            runCatching {
                                batteryOptLauncher.launch(
                                    Intent(
                                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                )
                            }
                        }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("🔔 Background notifications blocked", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = "Tap here to fix — required on Redmi/MIUI/HyperOS to receive messages when app is killed",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Text(
                        text = "Fix now",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }

        // Appearance
        item {
            SettingsSectionLabel("Appearance")
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Theme", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Dark Mode (Always On)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        // Keys & Devices
        item {
            SettingsSectionLabel("Keys & devices")
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = localIdentity?.keyFingerprint ?: "Initializing...",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(12.dp)
                    )
                }
                Text(
                    text = "PreKey #${localIdentity?.signedPreKeyId ?: 1} · ${localIdentity?.oneTimePreKeys?.size ?: 0} one-time keys",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onRotateSignedPreKey,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).testTag("rotate_spk_button")
                    ) {
                        Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Rotate key")
                    }
                    OutlinedButton(
                        onClick = onReplenishPreKeys,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).testTag("replenish_opk_button")
                    ) {
                        Icon(Icons.Filled.Lock, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("+8 keys")
                    }
                }
                if (devices.isNotEmpty()) {
                    devices.forEach { dev ->
                        Text(
                            text = "${dev.deviceName} · ${dev.platform}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        if (blockedUsers.isNotEmpty()) {
            item {
                SettingsSectionLabel("Blocked")
                Column(modifier = Modifier.padding(horizontal = 20.dp)) {
                    blockedUsers.forEach { blocked ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("@${blocked.username}", style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { onUnblockUser(blocked.blockedUid) }) {
                                Text("Unblock")
                            }
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }

        item {
            SettingsSectionLabel("App Updates")
            val updateScope = rememberCoroutineScope()
            val updateStatus by AppUpdateManager.status.collectAsStateWithLifecycle()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = updateStatus !is UpdateStatus.Checking) {
                        updateScope.launch { AppUpdateManager.checkForUpdates(manual = true) }
                    }
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = "Check for updates",
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = when (updateStatus) {
                                is UpdateStatus.Checking -> "Checking..."
                                is UpdateStatus.UpToDate -> "You're on the latest version (v${BuildConfig.VERSION_NAME})"
                                is UpdateStatus.Available -> "Update available: v${(updateStatus as UpdateStatus.Available).info.version}"
                                else -> "Installed: v${BuildConfig.VERSION_NAME}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                TextButton(
                    enabled = updateStatus !is UpdateStatus.Checking,
                    onClick = {
                        updateScope.launch { AppUpdateManager.checkForUpdates(manual = true) }
                    }
                ) {
                    Text("Check")
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showDeleteMessagesDialog = true }
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Delete all messages from server",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = "Permanently removes all encrypted messages. Contacts are kept.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onSignOut)
                    .padding(horizontal = 20.dp, vertical = 18.dp)
                    .testTag("sign_out_button"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Logout,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Sign out",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }

    if (showDeleteMessagesDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteMessagesDialog = false },
            title = { Text("Delete all messages?") },
            text = {
                Text("This will permanently delete all messages from the server across all chats. Your contacts and account will be untouched. This cannot be undone.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteAllServerMessages()
                        showDeleteMessagesDialog = false
                    }
                ) {
                    Text("Delete all", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteMessagesDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showEditProfileDialog) {
        var name by remember { mutableStateOf(publicProfile?.displayName ?: "") }
        var status by remember { mutableStateOf(publicProfile?.statusMessage ?: "") }
        AlertDialog(
            onDismissRequest = { showEditProfileDialog = false },
            title = { Text("Edit profile") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(60) },
                        label = { Text("Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = status,
                        onValueChange = { status = it.take(160) },
                        label = { Text("About") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = {
                        onUpdateProfile(name, status)
                        showEditProfileDialog = false
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditProfileDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun SettingsSectionLabel(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp)
    )
}

@Composable
private fun SettingsToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
