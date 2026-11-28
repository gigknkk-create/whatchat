package com.example.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.ConversationListItem
import com.example.data.PublicProfile
import com.example.data.UiState
import com.example.data.isEffectivelyOnline
import com.example.ui.components.EmptyStateView
import com.example.ui.components.UserAvatar
import com.example.ui.components.formatConversationTime
import com.example.ui.viewmodel.ChatFilter

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatListScreen(
    myProfile: PublicProfile?,
    conversationsState: UiState<List<ConversationListItem>>,
    presenceNowMillis: Long,
    selectedConversationId: String?,
    searchQuery: String,
    activeFilter: ChatFilter,
    onSearchQueryChange: (String) -> Unit,
    onFilterChange: (ChatFilter) -> Unit,
    onSelectConversation: (String) -> Unit,
    onOpenNewChat: () -> Unit,
    onOpenSelfNotes: () -> Unit,
    onTogglePin: (String, Boolean) -> Unit,
    onToggleArchive: (String, Boolean) -> Unit,
    onToggleMute: (String, Boolean) -> Unit,
    onClearHistory: (String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var actionTarget by remember { mutableStateOf<ConversationListItem?>(null) }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Minimal Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    UserAvatar(
                        displayName = myProfile?.displayName ?: "Me",
                        avatarBase64 = myProfile?.avatarBase64,
                        size = 36.dp,
                        online = false
                    )
                    Text(
                        text = stringResource(R.string.nav_chats),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                IconButton(
                    onClick = onOpenSelfNotes,
                    modifier = Modifier.testTag("saved_notes_shortcut")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Bookmark,
                        contentDescription = "Saved Notes",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Compact Search
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text(stringResource(R.string.search_chats_hint)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Search") },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedBorderColor = Color.Transparent,
                    focusedBorderColor = MaterialTheme.colorScheme.primary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .testTag("chat_search_input")
            )

            // Filter Chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = activeFilter == ChatFilter.ALL,
                    onClick = { onFilterChange(ChatFilter.ALL) },
                    label = { Text("All") },
                    modifier = Modifier.testTag("filter_all")
                )
                FilterChip(
                    selected = activeFilter == ChatFilter.UNREAD,
                    onClick = { onFilterChange(ChatFilter.UNREAD) },
                    label = { Text("Unread") },
                    modifier = Modifier.testTag("filter_unread")
                )
                FilterChip(
                    selected = activeFilter == ChatFilter.ARCHIVED,
                    onClick = { onFilterChange(ChatFilter.ARCHIVED) },
                    label = { Text("Archived") },
                    modifier = Modifier.testTag("filter_archived")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            when (conversationsState) {
                is UiState.Loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                is UiState.Error -> {
                    EmptyStateView(
                        icon = Icons.Filled.Forum,
                        title = "Unable to sync",
                        subtitle = conversationsState.message
                    )
                }
                is UiState.Success -> {
                    val filtered = remember(conversationsState.data, activeFilter, searchQuery) {
                        conversationsState.data.filter { item ->
                            val matchesFilter = when (activeFilter) {
                                ChatFilter.ALL -> !item.preference.archived
                                ChatFilter.UNREAD -> !item.preference.archived && item.preference.unreadCount > 0L
                                ChatFilter.ARCHIVED -> item.preference.archived
                            }
                            val q = searchQuery.trim().lowercase()
                            val matchesSearch = q.isEmpty() ||
                                (item.peerProfile?.displayName?.lowercase()?.contains(q) == true) ||
                                (item.peerProfile?.username?.lowercase()?.contains(q) == true) ||
                                (item.isSelfNotes && "saved notes".contains(q)) ||
                                item.previewText.lowercase().contains(q)
                            matchesFilter && matchesSearch
                        }
                    }

                    if (filtered.isEmpty()) {
                        EmptyStateView(
                            icon = Icons.Filled.Forum,
                            title = if (activeFilter == ChatFilter.ARCHIVED) "No archived chats" else stringResource(R.string.empty_chats_title),
                            subtitle = if (activeFilter == ChatFilter.ARCHIVED) null else stringResource(R.string.empty_chats_subtitle),
                            actionLabel = if (activeFilter == ChatFilter.ALL) "New chat" else null,
                            onAction = if (activeFilter == ChatFilter.ALL) onOpenNewChat else null,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 88.dp)
                        ) {
                            items(filtered, key = { it.conversation.id }) { item ->
                                val isSelected = item.conversation.id == selectedConversationId
                                val title = if (item.isSelfNotes) {
                                    stringResource(R.string.saved_notes_title)
                                } else {
                                    item.peerProfile?.displayName ?: "Contact"
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                            else Color.Transparent
                                        )
                                        .combinedClickable(
                                            onClick = { onSelectConversation(item.conversation.id) },
                                            onLongClick = { actionTarget = item }
                                        )
                                        .padding(horizontal = 16.dp, vertical = 12.dp)
                                        .testTag("chat_item_${item.conversation.id}"),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    UserAvatar(
                                        displayName = title,
                                        avatarBase64 = item.peerProfile?.avatarBase64,
                                        size = 50.dp,
                                        online = item.peerProfile.isEffectivelyOnline(presenceNowMillis),
                                        isSelfNotes = item.isSelfNotes
                                    )
                                    Spacer(Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text(
                                                    text = title,
                                                    style = MaterialTheme.typography.titleMedium,
                                                    fontWeight = if (item.preference.unreadCount > 0L) FontWeight.SemiBold else FontWeight.Medium,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (item.preference.pinned) {
                                                    Icon(
                                                        imageVector = Icons.Filled.PushPin,
                                                        contentDescription = "Pinned",
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(13.dp)
                                                    )
                                                }
                                                if (item.preference.muted) {
                                                    Icon(
                                                        imageVector = Icons.Filled.NotificationsOff,
                                                        contentDescription = "Muted",
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(13.dp)
                                                    )
                                                }
                                            }
                                            Text(
                                                text = formatConversationTime(item.lastTimestampMillis),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (item.preference.unreadCount > 0L) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(Modifier.height(3.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = item.previewText,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = if (item.isPeerTyping) MaterialTheme.colorScheme.secondary
                                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            if (item.preference.unreadCount > 0L) {
                                                Spacer(Modifier.width(8.dp))
                                                Surface(
                                                    shape = CircleShape,
                                                    color = MaterialTheme.colorScheme.primary
                                                ) {
                                                    Text(
                                                        text = item.preference.unreadCount.toString(),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onPrimary,
                                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                    modifier = Modifier.padding(start = 80.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = onOpenNewChat,
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shape = CircleShape,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(18.dp)
                .testTag("new_chat_fab")
        ) {
            Icon(Icons.Filled.Edit, contentDescription = "New chat")
        }
    }

    actionTarget?.let { target ->
        ModalBottomSheet(onDismissRequest = { actionTarget = null }) {
            val id = target.conversation.id
            val pref = target.preference
            Column(modifier = Modifier.padding(bottom = 24.dp)) {
                Text(
                    text = if (target.isSelfNotes) "Saved Notes" else (target.peerProfile?.displayName ?: "Chat"),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text(if (pref.pinned) "Unpin" else "Pin") },
                    leadingContent = { Icon(Icons.Filled.PushPin, contentDescription = null) },
                    modifier = Modifier.combinedClickable(onClick = {
                        onTogglePin(id, pref.pinned)
                        actionTarget = null
                    })
                )
                ListItem(
                    headlineContent = { Text(if (pref.archived) "Unarchive" else "Archive") },
                    leadingContent = {
                        Icon(if (pref.archived) Icons.Filled.Unarchive else Icons.Filled.Archive, contentDescription = null)
                    },
                    modifier = Modifier.combinedClickable(onClick = {
                        onToggleArchive(id, pref.archived)
                        actionTarget = null
                    })
                )
                ListItem(
                    headlineContent = { Text(if (pref.muted) "Unmute" else "Mute") },
                    leadingContent = {
                        Icon(if (pref.muted) Icons.Filled.NotificationsActive else Icons.Filled.NotificationsOff, contentDescription = null)
                    },
                    modifier = Modifier.combinedClickable(onClick = {
                        onToggleMute(id, pref.muted)
                        actionTarget = null
                    })
                )
                ListItem(
                    headlineContent = { Text("Clear history") },
                    leadingContent = { Icon(Icons.Filled.DeleteSweep, contentDescription = null) },
                    modifier = Modifier.combinedClickable(onClick = {
                        onClearHistory(id)
                        actionTarget = null
                    })
                )
                if (!target.isSelfNotes) {
                    ListItem(
                        headlineContent = {
                            Text("Delete chat", color = MaterialTheme.colorScheme.error)
                        },
                        leadingContent = {
                            Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        },
                        modifier = Modifier.combinedClickable(onClick = {
                            onDeleteConversation(id)
                            actionTarget = null
                        })
                    )
                }
            }
        }
    }
}
