package com.hyouka.quasarplayer.iosui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.sync.SyncCommandAction
import com.hyouka.quasarplayer.sync.SyncRemoteLibrary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IosSyncScreen(
    state: IosUiSnapshot,
    actions: IosPlatformActions
) {
    var showRenameDialog by remember { mutableStateOf(false) }
    var showCreateGroupDialog by remember { mutableStateOf(false) }
    var showManualIpDialog by remember { mutableStateOf(false) }
    var browsingLib by remember { mutableStateOf<SyncRemoteLibrary?>(null) }

    val myGroup = state.syncIdentity.groupId
    val groupPeers = state.syncPeers.filter { !myGroup.isNullOrBlank() && it.groupId == myGroup }
    val nearbyPeers = state.syncPeers.filter { myGroup.isNullOrBlank() || it.groupId != myGroup }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Sync", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { showManualIpDialog = true }) {
                Icon(Icons.Default.Add, contentDescription = "Add IP")
            }
            IconButton(onClick = { actions.syncScanNow() }) {
                Icon(Icons.Default.Refresh, contentDescription = "Scan LAN")
            }
        }

        // Device & Group Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(state.syncIdentity.deviceName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "IP: ${state.syncLocalIp} • iOS",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = { showRenameDialog = true }) { Text("Rename") }
                }

                HorizontalDivider()

                val gName = state.syncIdentity.groupName
                if (!gName.isNullOrBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Groups, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(gName, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { actions.syncLeaveGroup() }) {
                            Text("Leave", color = MaterialTheme.colorScheme.error)
                        }
                    }
                } else {
                    Button(
                        onClick = { showCreateGroupDialog = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.GroupAdd, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Create Sync Group")
                    }
                }

                if (!state.syncStatusMessage.isNullOrBlank()) {
                    Text(
                        state.syncStatusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // Incoming Invites
        if (state.syncInvites.isNotEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Incoming Invites", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    state.syncInvites.forEach { invite ->
                        Text("${invite.fromDeviceName} invited you to '${invite.groupName}'", style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { actions.syncAcceptInvite(invite) }, modifier = Modifier.weight(1f)) {
                                Text("Accept")
                            }
                            OutlinedButton(onClick = { actions.syncDeclineInvite(invite) }, modifier = Modifier.weight(1f)) {
                                Text("Decline")
                            }
                        }
                    }
                }
            }
        }

        // Group Devices
        if (groupPeers.isNotEmpty()) {
            Text("Group Devices", style = MaterialTheme.typography.titleMedium)
            groupPeers.forEach { peer ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(peer.deviceName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Text("${peer.platform} • ${peer.host}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            FilledTonalButton(onClick = {
                                actions.syncFetchPeerLibrary(peer) { lib, _ ->
                                    if (lib != null) browsingLib = lib
                                }
                            }) {
                                Text("Library")
                            }
                        }

                        if (!peer.playback.trackTitle.isNullOrBlank()) {
                            Text(
                                "${if (peer.playback.isPlaying) "Playing" else "Paused"}: ${peer.playback.trackTitle}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = { actions.syncSendCommand(peer, SyncCommandAction.SHUFFLE) }) {
                                Icon(
                                    Icons.Default.Shuffle,
                                    contentDescription = "Shuffle",
                                    tint = if (peer.playback.shuffleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { actions.syncSendCommand(peer, SyncCommandAction.PREVIOUS) }) {
                                Icon(Icons.Default.SkipPrevious, contentDescription = "Previous")
                            }
                            FilledIconButton(
                                onClick = { actions.syncSendCommand(peer, SyncCommandAction.PLAY_PAUSE) },
                                shape = CircleShape
                            ) {
                                Icon(
                                    if (peer.playback.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = "Play/Pause"
                                )
                            }
                            IconButton(onClick = { actions.syncSendCommand(peer, SyncCommandAction.NEXT) }) {
                                Icon(Icons.Default.SkipNext, contentDescription = "Next")
                            }
                            IconButton(onClick = { actions.syncSendCommand(peer, SyncCommandAction.REPEAT) }) {
                                Icon(
                                    if (peer.playback.repeatMode == 1) Icons.Default.RepeatOne else Icons.Default.Repeat,
                                    contentDescription = "Repeat",
                                    tint = if (peer.playback.repeatMode > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // Nearby Devices
        Text("Nearby Devices on Wi-Fi", style = MaterialTheme.typography.titleMedium)
        if (nearbyPeers.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "No other devices found yet. Keep both devices on the same Wi-Fi, or tap + to add an IP.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp)
                )
            }
        } else {
            nearbyPeers.forEach { peer ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(peer.deviceName, style = MaterialTheme.typography.titleSmall)
                            Text("${peer.platform} • ${peer.host}:${peer.port}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Button(onClick = { actions.syncInvitePeer(peer) }) { Text("Invite") }
                    }
                }
            }
        }
    }

    if (showRenameDialog) {
        var name by remember { mutableStateOf(state.syncIdentity.deviceName) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename Device") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
            confirmButton = {
                Button(onClick = {
                    if (name.isNotBlank()) actions.syncUpdateDeviceName(name.trim())
                    showRenameDialog = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") } }
        )
    }

    if (showCreateGroupDialog) {
        var gName by remember { mutableStateOf("${state.syncIdentity.deviceName}'s Group") }
        AlertDialog(
            onDismissRequest = { showCreateGroupDialog = false },
            title = { Text("Create Sync Group") },
            text = { OutlinedTextField(value = gName, onValueChange = { gName = it }, singleLine = true) },
            confirmButton = {
                Button(onClick = {
                    if (gName.isNotBlank()) actions.syncCreateGroup(gName.trim())
                    showCreateGroupDialog = false
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreateGroupDialog = false }) { Text("Cancel") } }
        )
    }

    if (showManualIpDialog) {
        var ip by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showManualIpDialog = false },
            title = { Text("Add Device by IP") },
            text = { OutlinedTextField(value = ip, onValueChange = { ip = it }, placeholder = { Text("192.168.1.42") }, singleLine = true) },
            confirmButton = {
                Button(onClick = {
                    if (ip.isNotBlank()) actions.syncAddManualPeer(ip.trim())
                    showManualIpDialog = false
                }) { Text("Connect") }
            },
            dismissButton = { TextButton(onClick = { showManualIpDialog = false }) { Text("Cancel") } }
        )
    }

    val lib = browsingLib
    if (lib != null) {
        ModalBottomSheet(onDismissRequest = { browsingLib = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("${lib.deviceName}'s Library", style = MaterialTheme.typography.titleLarge)
                if (lib.playlists.isNotEmpty()) {
                    Text("Playlists (${lib.playlists.size})", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    lib.playlists.forEach { pl ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(pl.name, style = MaterialTheme.typography.bodyMedium)
                                Text("${pl.trackCount} songs", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Button(onClick = {
                                PlaylistShareCodec.decode(pl.shareCode)?.let { actions.importSharedPlaylist(it) }
                                browsingLib = null
                            }) { Text("Import") }
                        }
                    }
                    HorizontalDivider()
                }
                Text("Songs (${lib.tracks.size})", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                val alreadyInLibraryCodes = remember(lib, state.tracks) {
                    PlaylistShareCodec.findAlreadyDownloadedShareCodes(
                        shareCodes = lib.tracks.map { it.shareCode },
                        libraryTracks = state.tracks
                    )
                }
                lib.tracks.forEach { tr ->
                    val alreadyLocal = tr.shareCode in alreadyInLibraryCodes
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(tr.artist ?: "Unknown Artist", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                        if (alreadyLocal) {
                            AssistChip(
                                onClick = {},
                                label = { Text("In Library") },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            )
                        } else if (tr.isDownloadable && state.downloaderEnabled) {
                            FilledTonalButton(onClick = {
                                PlaylistShareCodec.decodeTrack(tr.shareCode)?.let { actions.importSingleSharedTrack(it) }
                            }) { Text("Get") }
                        }
                    }
                }
            }
        }
    }
}
