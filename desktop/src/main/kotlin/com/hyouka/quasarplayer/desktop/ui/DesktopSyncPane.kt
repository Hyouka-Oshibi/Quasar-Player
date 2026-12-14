package com.hyouka.quasarplayer.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.desktop.DesktopLibraryRepository
import com.hyouka.quasarplayer.sync.QuasarSyncEngine
import com.hyouka.quasarplayer.sync.SyncCommandAction
import com.hyouka.quasarplayer.sync.SyncPeer
import com.hyouka.quasarplayer.sync.SyncRemoteLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DesktopSyncPane(
    syncEngine: QuasarSyncEngine,
    localTracks: List<Track>,
    libraryRepository: DesktopLibraryRepository,
    onImportPlaylistCode: (String) -> Unit,
    onImportTrackCode: (String) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val identity by syncEngine.identity.collectAsState()
    val peers by syncEngine.peers.collectAsState()
    val incomingInvites by syncEngine.incomingInvites.collectAsState()
    val localIp by syncEngine.localIp.collectAsState()

    var showEditNameDialog by remember { mutableStateOf(false) }
    var showCreateOrRenameGroupDialog by remember { mutableStateOf(false) }
    var showManualIpDialog by remember { mutableStateOf(false) }

    // Peer library browser state
    var browsingPeer by remember { mutableStateOf<SyncPeer?>(null) }
    var remoteLibrary by remember { mutableStateOf<SyncRemoteLibrary?>(null) }
    var isLoadingLibrary by remember { mutableStateOf(false) }
    var libraryTab by remember { mutableStateOf(0) } // 0 = Songs, 1 = Playlists
    var libraryFilter by remember { mutableStateOf("") }
    var alreadyInLibraryCodes by remember { mutableStateOf<Set<String>>(emptySet()) }

    LaunchedEffect(remoteLibrary, localTracks) {
        val lib = remoteLibrary
        if (lib == null) {
            alreadyInLibraryCodes = emptySet()
        } else {
            alreadyInLibraryCodes = withContext(Dispatchers.IO) {
                PlaylistShareCodec.findAlreadyDownloadedShareCodes(
                    shareCodes = lib.tracks.map { it.shareCode },
                    libraryTracks = localTracks,
                    readPurl = { libraryRepository.readPurlFromTrack(it) }
                )
            }
        }
    }

    fun openPeerLibrary(peer: SyncPeer) {
        browsingPeer = peer
        remoteLibrary = null
        libraryFilter = ""
        libraryTab = 0
        scope.launch {
            isLoadingLibrary = true
            val res = syncEngine.fetchPeerLibrary(peer)
            isLoadingLibrary = false
            if (res.isSuccess) {
                remoteLibrary = res.getOrThrow()
            } else {
                onShowMessage("Could not load ${peer.deviceName}'s library: ${res.exceptionOrNull()?.message}")
                browsingPeer = null
            }
        }
    }

    // If browsing a group peer's library, render the inline library browser
    val activeBrowsePeer = browsingPeer
    if (activeBrowsePeer != null) {
        Column(modifier = modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                IconButton(onClick = { browsingPeer = null }, modifier = Modifier.handCursor()) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Sync")
                }
                Icon(
                    platformIcon(activeBrowsePeer.platform),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "${activeBrowsePeer.deviceName}'s Library",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${activeBrowsePeer.host} • Import tracks or playlists directly",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = { openPeerLibrary(activeBrowsePeer) },
                    enabled = !isLoadingLibrary,
                    modifier = Modifier.handCursor()
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh Library")
                }
            }

            if (isLoadingLibrary) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator()
                        Text("Fetching ${activeBrowsePeer.deviceName}'s library...", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                val lib = remoteLibrary
                if (lib != null) {
                    PrimaryTabRow(selectedTabIndex = libraryTab) {
                        Tab(
                            selected = libraryTab == 0,
                            onClick = { libraryTab = 0 },
                            text = { Text("Songs (${lib.tracks.size})") },
                            modifier = Modifier.handCursor()
                        )
                        Tab(
                            selected = libraryTab == 1,
                            onClick = { libraryTab = 1 },
                            text = { Text("Playlists (${lib.playlists.size})") },
                            modifier = Modifier.handCursor()
                        )
                    }

                    OutlinedTextField(
                        value = libraryFilter,
                        onValueChange = { libraryFilter = it },
                        placeholder = { Text(if (libraryTab == 0) "Filter peer songs..." else "Filter peer playlists...") },
                        singleLine = true,
                        shape = QuasarShapes.Control,
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (libraryFilter.isNotEmpty()) {
                                IconButton(onClick = { libraryFilter = "" }, modifier = Modifier.handCursor()) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear")
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
                    )

                    val q = libraryFilter.trim().lowercase()
                    if (libraryTab == 0) {
                        val filteredSongs = remember(lib.tracks, q) {
                            if (q.isEmpty()) lib.tracks else lib.tracks.filter {
                                it.title.lowercase().contains(q) || (it.artist?.lowercase()?.contains(q) == true)
                            }
                        }
                        if (filteredSongs.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("No songs found", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(filteredSongs, key = { it.id }) { rt ->
                                    val alreadyLocal = rt.shareCode in alreadyInLibraryCodes

                                    Surface(
                                        shape = QuasarShapes.Control,
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.MusicNote,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    rt.title,
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                val sub = buildString {
                                                    append(rt.artist ?: "Unknown Artist")
                                                    if (rt.durationMs > 0L) append(" • ${formatDurationMs(rt.durationMs)}")
                                                }
                                                Text(
                                                    sub,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            if (alreadyLocal) {
                                                AssistChip(
                                                    onClick = { onImportTrackCode(rt.shareCode) },
                                                    shape = QuasarShapes.Control,
                                                    label = { Text("In Library") },
                                                    leadingIcon = { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                                    modifier = Modifier.handCursor()
                                                )
                                            } else {
                                                Button(
                                                    onClick = { onImportTrackCode(rt.shareCode) },
                                                    shape = QuasarShapes.Control,
                                                    modifier = Modifier.handCursor()
                                                ) {
                                                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("Import")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        val filteredPlaylists = remember(lib.playlists, q) {
                            if (q.isEmpty()) lib.playlists else lib.playlists.filter {
                                it.name.lowercase().contains(q) || (it.author?.lowercase()?.contains(q) == true)
                            }
                        }
                        if (filteredPlaylists.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("No playlists found", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(filteredPlaylists, key = { it.name }) { rp ->
                                    Surface(
                                        shape = QuasarShapes.Control,
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            Icon(
                                                Icons.AutoMirrored.Filled.PlaylistPlay,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(28.dp)
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    rp.name,
                                                    style = MaterialTheme.typography.titleMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                val sub = buildString {
                                                    append("${rp.trackCount} ${if (rp.trackCount == 1) "track" else "tracks"}")
                                                    if (rp.totalDurationMs > 0L) append(" • ${formatTotalDuration(rp.totalDurationMs)}")
                                                    if (!rp.author.isNullOrBlank()) append(" • by ${rp.author}")
                                                }
                                                Text(
                                                    sub,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (!rp.note.isNullOrBlank()) {
                                                    Text(
                                                        "\"${rp.note}\"",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            Button(
                                                onClick = { onImportPlaylistCode(rp.shareCode) },
                                                shape = QuasarShapes.Control,
                                                modifier = Modifier.handCursor()
                                            ) {
                                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Import")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return
    }

    // ---- Main Sync Dashboard ----
    val myGroupId = identity.groupId
    val groupPeers = remember(peers, myGroupId) {
        if (myGroupId.isNullOrBlank()) emptyList() else peers.filter { it.groupId == myGroupId }
    }
    val nearbyPeers = remember(peers, myGroupId) {
        if (myGroupId.isNullOrBlank()) peers else peers.filter { it.groupId != myGroupId }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("LAN Sync", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "Connect Quasar devices on the same Wi-Fi to share libraries & control playback.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { showManualIpDialog = true },
                    shape = QuasarShapes.Control,
                    modifier = Modifier.height(40.dp).handCursor()
                ) {
                    Icon(Icons.Default.AddLink, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add IP")
                }
                Button(
                    onClick = {
                        syncEngine.scanNow()
                        onShowMessage("Scanning local Wi-Fi...")
                    },
                    shape = QuasarShapes.Control,
                    modifier = Modifier.height(40.dp).handCursor()
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Scan")
                }
            }
        }

        // Incoming Invites Banner(s)
        incomingInvites.forEach { invite ->
            Surface(
                shape = QuasarShapes.Container,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(Icons.Default.GroupAdd, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Group Invite: ${invite.groupName}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "${invite.fromDeviceName} (${invite.fromHost}) invited this device to sync.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    OutlinedButton(
                        onClick = { syncEngine.declineInvite(invite) },
                        shape = QuasarShapes.Control,
                        modifier = Modifier.handCursor()
                    ) { Text("Decline") }
                    Button(
                        onClick = {
                            scope.launch {
                                syncEngine.acceptInvite(invite)
                                onShowMessage("Joined group \"${invite.groupName}\"")
                            }
                        },
                        shape = QuasarShapes.Control,
                        modifier = Modifier.handCursor()
                    ) { Text("Accept") }
                }
            }
        }

        // This Device Card
        Surface(
            shape = QuasarShapes.Container,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Icon(
                    platformIcon(identity.platform),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "This Device",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        identity.deviceName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "LAN IP: $localIp:${syncEngine.boundHttpPort} • Visible on Wi-Fi",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = { showEditNameDialog = true },
                    shape = QuasarShapes.Control,
                    modifier = Modifier.height(40.dp).handCursor()
                ) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Rename")
                }
            }
        }

        // Sync Group Section
        Surface(
            shape = QuasarShapes.Container,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (myGroupId != null) "Group: ${identity.groupName ?: "My Group"}" else "Sync Group",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = if (myGroupId != null) "${groupPeers.size + 1} device(s) in group • Share libraries & remote control playback"
                            else "Create a group or invite any nearby device to sync libraries and control playback.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (myGroupId == null) {
                            Button(
                                onClick = { showCreateOrRenameGroupDialog = true },
                                shape = QuasarShapes.Control,
                                modifier = Modifier.height(40.dp).handCursor()
                            ) {
                                Icon(Icons.Default.GroupAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Create Group")
                            }
                        } else {
                            OutlinedButton(
                                onClick = { showCreateOrRenameGroupDialog = true },
                                shape = QuasarShapes.Control,
                                modifier = Modifier.height(40.dp).handCursor()
                            ) { Text("Rename") }
                            OutlinedButton(
                                onClick = {
                                    syncEngine.leaveGroup()
                                    onShowMessage("Left sync group")
                                },
                                shape = QuasarShapes.Control,
                                modifier = Modifier.height(40.dp).handCursor()
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Leave")
                            }
                        }
                    }
                }

                if (myGroupId != null) {
                    if (groupPeers.isEmpty()) {
                        Text(
                            "No other devices in this group are online yet. Invite a nearby device below!",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        groupPeers.forEach { peer ->
                            GroupPeerControlCard(
                                peer = peer,
                                onBrowseLibrary = { openPeerLibrary(peer) },
                                onSendCommand = { action ->
                                    scope.launch {
                                        val res = syncEngine.sendCommand(peer, action)
                                        if (res.isFailure) {
                                            onShowMessage("Failed: ${res.exceptionOrNull()?.message}")
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }

        // Nearby Devices Section
        Surface(
            shape = QuasarShapes.Container,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Nearby Devices on Wi-Fi (${nearbyPeers.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )

                if (nearbyPeers.isEmpty()) {
                    Text(
                        "No other Quasar Player devices detected yet. Make sure both devices are on the same Wi-Fi network (or click Add IP above).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    nearbyPeers.forEach { peer ->
                        Surface(
                            shape = QuasarShapes.Control,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    platformIcon(peer.platform),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(26.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(peer.deviceName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                                    val sub = buildString {
                                        append("${peer.platform.lowercase().replaceFirstChar { it.uppercase() }} • ${peer.host}")
                                        if (!peer.groupName.isNullOrBlank()) append(" • in \"${peer.groupName}\"")
                                    }
                                    Text(
                                        sub,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Button(
                                    onClick = {
                                        scope.launch {
                                            val res = syncEngine.invitePeer(peer)
                                            if (res.isSuccess) {
                                                onShowMessage("Sent group invite to ${peer.deviceName}")
                                            } else {
                                                onShowMessage("Invite failed: ${res.exceptionOrNull()?.message}")
                                            }
                                        }
                                    },
                                    shape = QuasarShapes.Control,
                                    modifier = Modifier.handCursor()
                                ) {
                                    Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Invite")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // ---- Dialogs ----
    if (showEditNameDialog) {
        var nameInput by remember { mutableStateOf(identity.deviceName) }
        AlertDialog(
            onDismissRequest = { showEditNameDialog = false },
            shape = QuasarShapes.Container,
            title = { Text("Device Display Name") },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it.take(40) },
                    label = { Text("Name visible on Wi-Fi") },
                    singleLine = true,
                    shape = QuasarShapes.Control,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        syncEngine.updateDeviceName(nameInput)
                        showEditNameDialog = false
                        onShowMessage("Device renamed to \"${nameInput.trim()}\"")
                    },
                    enabled = nameInput.trim().isNotEmpty(),
                    shape = QuasarShapes.Control
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showEditNameDialog = false }, shape = QuasarShapes.Control) { Text("Cancel") }
            }
        )
    }

    if (showCreateOrRenameGroupDialog) {
        val isEditing = myGroupId != null
        var groupInput by remember {
            mutableStateOf(identity.groupName ?: "${identity.deviceName}'s Group")
        }
        AlertDialog(
            onDismissRequest = { showCreateOrRenameGroupDialog = false },
            shape = QuasarShapes.Container,
            title = { Text(if (isEditing) "Rename Group" else "Create Sync Group") },
            text = {
                OutlinedTextField(
                    value = groupInput,
                    onValueChange = { groupInput = it.take(40) },
                    label = { Text("Group name") },
                    singleLine = true,
                    shape = QuasarShapes.Control,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isEditing) syncEngine.renameGroup(groupInput)
                        else syncEngine.createGroup(groupInput)
                        showCreateOrRenameGroupDialog = false
                        onShowMessage(if (isEditing) "Group renamed" else "Group created")
                    },
                    enabled = groupInput.trim().isNotEmpty(),
                    shape = QuasarShapes.Control
                ) { Text(if (isEditing) "Save" else "Create") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateOrRenameGroupDialog = false }, shape = QuasarShapes.Control) { Text("Cancel") }
            }
        )
    }

    if (showManualIpDialog) {
        var ipInput by remember { mutableStateOf("") }
        var isConnecting by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showManualIpDialog = false },
            shape = QuasarShapes.Container,
            title = { Text("Add Device by IP") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Enter the other device's LAN IP shown on its Sync page (e.g. 192.168.1.42).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = ipInput,
                        onValueChange = { ipInput = it },
                        label = { Text("IP address (or IP:port)") },
                        singleLine = true,
                        shape = QuasarShapes.Control,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            isConnecting = true
                            val res = syncEngine.addManualPeer(ipInput)
                            isConnecting = false
                            if (res.isSuccess) {
                                onShowMessage("Connected to ${res.getOrThrow().deviceName}")
                                showManualIpDialog = false
                            } else {
                                onShowMessage(res.exceptionOrNull()?.message ?: "Could not connect")
                            }
                        }
                    },
                    enabled = ipInput.trim().isNotEmpty() && !isConnecting,
                    shape = QuasarShapes.Control
                ) { Text(if (isConnecting) "Connecting..." else "Connect") }
            },
            dismissButton = {
                TextButton(onClick = { showManualIpDialog = false }, shape = QuasarShapes.Control) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun GroupPeerControlCard(
    peer: SyncPeer,
    onBrowseLibrary: () -> Unit,
    onSendCommand: (SyncCommandAction) -> Unit
) {
    val pb = peer.playback
    Surface(
        shape = QuasarShapes.Control,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(
            1.dp,
            if (pb.isPlaying) MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    platformIcon(peer.platform),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(peer.deviceName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "${peer.host} • ${if (pb.isPlaying) "Playing" else "Paused"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (pb.isPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Button(
                    onClick = onBrowseLibrary,
                    shape = QuasarShapes.Control,
                    modifier = Modifier.height(38.dp).handCursor()
                ) {
                    Icon(Icons.Default.LibraryMusic, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Library")
                }
            }

            // Now Playing Track info on the remote device
            Surface(
                shape = QuasarShapes.Small,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(
                        text = pb.trackTitle ?: "Nothing Playing",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = buildString {
                        append(pb.trackArtist ?: "Idle")
                        if (!pb.activePlaylistName.isNullOrBlank()) append(" • (${pb.activePlaylistName})")
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Full 5 Playing-Screen Transport Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { onSendCommand(SyncCommandAction.SHUFFLE) },
                    modifier = Modifier.handCursor()
                ) {
                    Icon(
                        Icons.Default.Shuffle,
                        contentDescription = "Toggle Shuffle",
                        tint = if (pb.shuffleEnabled) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                IconButton(
                    onClick = { onSendCommand(SyncCommandAction.PREVIOUS) },
                    modifier = Modifier.handCursor()
                ) {
                    Icon(Icons.Default.SkipPrevious, contentDescription = "Previous")
                }

                FilledIconButton(
                    onClick = { onSendCommand(SyncCommandAction.PLAY_PAUSE) },
                    shape = QuasarShapes.Control,
                    modifier = Modifier.size(48.dp).handCursor()
                ) {
                    Icon(
                        if (pb.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (pb.isPlaying) "Pause" else "Play",
                        modifier = Modifier.size(26.dp)
                    )
                }

                IconButton(
                    onClick = { onSendCommand(SyncCommandAction.NEXT) },
                    modifier = Modifier.handCursor()
                ) {
                    Icon(Icons.Default.SkipNext, contentDescription = "Next")
                }

                IconButton(
                    onClick = { onSendCommand(SyncCommandAction.REPEAT) },
                    modifier = Modifier.handCursor()
                ) {
                    val (repIcon, repTint) = when (pb.repeatMode) {
                        1 -> Icons.Default.RepeatOne to MaterialTheme.colorScheme.primary
                        2 -> Icons.Default.Repeat to MaterialTheme.colorScheme.primary
                        else -> Icons.Default.Repeat to MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Icon(repIcon, contentDescription = "Cycle Repeat", tint = repTint)
                }
            }
        }
    }
}

private fun platformIcon(platform: String): ImageVector = when (platform.uppercase()) {
    "ANDROID", "IOS" -> Icons.Default.Smartphone
    "MACOS" -> Icons.Default.LaptopMac
    else -> Icons.Default.Computer
}
