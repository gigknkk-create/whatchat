package com.example.ui.screens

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import com.example.data.PublicProfile
import com.example.data.UserContact
import com.example.data.isEffectivelyOnline
import com.example.ui.components.EmptyStateView
import com.example.ui.components.UserAvatar

@Composable
fun ContactsScreen(
    myUsername: String,
    contacts: List<UserContact>,
    profileCache: Map<String, PublicProfile>,
    presenceNowMillis: Long,
    searchResult: PublicProfile?,
    searchStatus: String?,
    isSearching: Boolean,
    onSearchUsername: (String) -> Unit,
    onStartChat: (PublicProfile) -> Unit,
    onStartAudioCall: (PublicProfile) -> Unit,
    onStartVideoCall: (PublicProfile) -> Unit,
    onVerifySafetyNumber: (String, String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    var usernameQuery by remember { mutableStateOf("") }

    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.nav_contacts),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "@$myUsername",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = usernameQuery,
                    onValueChange = {
                        usernameQuery = it.lowercase().filter { ch -> ch in 'a'..'z' || ch in '0'..'9' || ch == '_' || ch == '@' }.take(25)
                    },
                    placeholder = { Text(stringResource(R.string.search_username_hint)) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Search username") },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        unfocusedBorderColor = Color.Transparent,
                        focusedBorderColor = MaterialTheme.colorScheme.primary
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("contact_username_search")
                )
                Button(
                    onClick = { onSearchUsername(usernameQuery) },
                    enabled = usernameQuery.removePrefix("@").length >= 3 && !isSearching,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier
                        .height(50.dp)
                        .testTag("find_username_button")
                ) {
                    if (isSearching) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Find")
                    }
                }
            }

            if (searchStatus != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = searchStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (searchResult != null) {
                Spacer(Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        UserAvatar(
                            displayName = searchResult.displayName,
                            avatarBase64 = searchResult.avatarBase64,
                            size = 44.dp,
                            online = searchResult.isEffectivelyOnline(presenceNowMillis)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = searchResult.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "@${searchResult.username}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Button(
                            onClick = { onStartChat(searchResult) },
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.testTag("start_found_chat_button")
                        ) {
                            Text("Message")
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (contacts.isEmpty()) {
            EmptyStateView(
                icon = Icons.Filled.PersonAdd,
                title = stringResource(R.string.empty_contacts_title),
                subtitle = stringResource(R.string.empty_contacts_subtitle),
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 4.dp)
            ) {
                items(contacts, key = { it.contactUid }) { contact ->
                    val cached = profileCache[contact.contactUid]
                    val profile = cached ?: PublicProfile(
                        userId = contact.contactUid,
                        username = contact.username,
                        displayName = contact.displayName
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onStartChat(profile) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        UserAvatar(
                            displayName = profile.displayName,
                            avatarBase64 = profile.avatarBase64,
                            size = 46.dp,
                            online = profile.isEffectivelyOnline(presenceNowMillis)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = profile.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "@${profile.username}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { onStartAudioCall(profile) }) {
                            Icon(
                                imageVector = Icons.Filled.Call,
                                contentDescription = "Audio call",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(onClick = { onStartVideoCall(profile) }) {
                            Icon(
                                imageVector = Icons.Filled.Videocam,
                                contentDescription = "Video call",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        modifier = Modifier.padding(start = 74.dp)
                    )
                }
            }
        }
    }
}
