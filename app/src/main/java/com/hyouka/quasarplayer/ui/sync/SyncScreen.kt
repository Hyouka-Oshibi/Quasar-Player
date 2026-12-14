package com.hyouka.quasarplayer.ui.sync

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyouka.quasarplayer.data.*
import com.hyouka.quasarplayer.playback.PlayerController
import com.hyouka.quasarplayer.source.Downloader
import com.hyouka.quasarplayer.source.SourceExtractor
import com.hyouka.quasarplayer.sync.QuasarSyncEngine
import com.hyouka.quasarplayer.sync.SyncCommandAction
import com.hyouka.quasarplayer.sync.SyncPeer
import com.hyouka.quasarplayer.sync.SyncRemoteLibrary
import com.hyouka.quasarplayer.ui.common.ImportPlaylistPreviewDialog
import com.hyouka.quasarplayer.ui.common.SharedSongDetectedDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncScreen(
    syncEngine: QuasarSyncEngine,
    libraryRepository: LibraryRepository,
    sourceExtractor: SourceExtractor,
    downloader: Downloader,
    playerController: PlayerController,
    playlistImporter: PlaylistImporter,
    onLibraryUpdated: () -> Unit,
    onShowTrackInLibrary: (String) -> Unit,
    onOpenPlaylistsTab: () -> Unit,
    onSearchOnline: (String) -> Unit
) {
    val context = LocalContext.current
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
    var libraryTab by remember { mutableIntStateOf(0) }
    var libraryFilter by remember { mutableStateOf("") }

    // Existing code-import dialogs reused seamlessly
    var pendingSharedTrack by remember { mutableStateOf<SharedTrack?>(null) }
    var pendingImportPlan by remember { mutableStateOf<PlaylistImportPlan?>(null) }
    var pendingImportName by remember { mutableStateOf("") }
    var existingPlaylists by remember { mutableStateOf<List<Playlist>>(emptyList()) }

    // Precomputed set of peer-library track share codes that already exist in our local library
    val playlistImportVersion by playlistImporter.libraryVersion.collectAsState()
    var libraryRefreshTick by remember { mutableIntStateOf(0) }
    var alreadyInLibraryCodes by remember { mutableStateOf<Set<String>>(emptySet()) }

    LaunchedEffect(remoteLibrary, libraryRefreshTick, playlistImportVersion) {
        val lib = remoteLibrary
        if (lib == null) {
            alreadyInLibraryCodes = emptySet()
        } else {
            alreadyInLibraryCodes = withContext(Dispatchers.IO) {
                val localTracks = libraryRepository.loadCachedIndex()
                PlaylistShareCodec.findAlreadyDownloadedShareCodes(
                    shareCodes = lib.tracks.map { it.shareCode },
                    libraryTracks = localTracks,
                    readPurl = { libraryRepository.readOpusPurl(it) }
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
                Toast.makeText(
                    context,
                    "Could not load ${peer.deviceName}'s library: ${res.exceptionOrNull()?.message}",
                    Toast.LENGTH_SHORT
                ).show()
                browsingPeer = null
            }
        }
    }

    fun triggerPlaylistImport(shareCode: String) {
        val decoded = PlaylistShareCodec.decode(shareCode) ?: return
        scope.launch(Dispatchers.IO) {
            val tracks = libraryRepository.loadCachedIndex()
            val pls = libraryRepository.listPlaylists()
            val plan = PlaylistShareCodec.buildImportPlan(
                shared = decoded,
                libraryTracks = tracks,
                readPurl = { libraryRepository.readOpusPurl(it) }
            )
            val suggested = libraryRepository.generateUniquePlaylistName(decoded.name, pls)
            withContext(Dispatchers.Main) {
                existingPlaylists = pls
                pendingImportName = suggested
                pendingImportPlan = plan
            }
        }
    }

    // ---- Inline Peer Library Browser ----
    val activeBrowsePeer = browsingPeer
    if (activeBrowsePeer != null) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(onClick = { browsingPeer = null }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Sync")
                }
                Icon(
                    syncPlatformIcon(activeBrowsePeer.platform),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "${activeBrowsePeer.deviceName}'s Library",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        activeBrowsePeer.host,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { openPeerLibrary(activeBrowsePeer) }, enabled = !isLoadingLibrary) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                }
            }

            if (isLoadingLibrary) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator()
                        Text("Loading ${activeBrowsePeer.deviceName}'s library...", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                val lib = remoteLibrary
                if (lib != null) {
                    PrimaryTabRow(selectedTabIndex = libraryTab) {
                        Tab(
                            selected = libraryTab == 0,
                            onClick = { libraryTab = 0 },
                            text = { Text("Songs (${lib.tracks.size})") }
                        )
                        Tab(
                            selected = libraryTab == 1,
                            onClick = { libraryTab = 1 },
                            text = { Text("Playlists (${lib.playlists.size})") }
                        )
                    }

                    OutlinedTextField(
                        value = libraryFilter,
                        onValueChange = { libraryFilter = it },
                        placeholder = { Text(if (libraryTab == 0) "Filter songs..." else "Filter playlists...") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (libraryFilter.isNotEmpty()) {
                                IconButton(onClick = { libraryFilter = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear")
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    )

                    val q = libraryFilter.trim().lowercase()
                    if (libraryTab == 0) {
                        val songs = remember(lib.tracks, q) {
                            if (q.isEmpty()) lib.tracks else lib.tracks.filter {
                                it.title.lowercase().contains(q) || (it.artist?.lowercase()?.contains(q) == true)
                            }
                        }
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(songs, key = { it.id }) { rt ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(Icons.Default.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(rt.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                rt.artist ?: "Unknown Artist",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        val alreadyLocal = rt.shareCode in alreadyInLibraryCodes
                                        if (alreadyLocal) {
                                            AssistChip(
                                                onClick = {
                                                    PlaylistShareCodec.decodeTrack(rt.shareCode)?.let {
                                                        pendingSharedTrack = it
                                                    }
                                                },
                                                shape = RoundedCornerShape(12.dp),
                                                label = { Text("In Library") },
                                                leadingIcon = {
                                                    Icon(
                                                        Icons.Default.Check,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            )
                                        } else {
                                            Button(
                                                onClick = {
                                                    PlaylistShareCodec.decodeTrack(rt.shareCode)?.let {
                                                        pendingSharedTrack = it
                                                    }
                                                },
                                                shape = RoundedCornerShape(12.dp),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                            ) {
                                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Import")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        val playlists = remember(lib.playlists, q) {
                            if (q.isEmpty()) lib.playlists else lib.playlists.filter {
                                it.name.lowercase().contains(q) || (it.author?.lowercase()?.contains(q) == true)
                            }
                        }
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(playlists, key = { it.name }) { rp ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.PlaylistPlay,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(26.dp)
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(rp.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            val sub = buildString {
                                                append("${rp.trackCount} ${if (rp.trackCount == 1) "track" else "tracks"}")
                                                if (!rp.author.isNullOrBlank()) append(" • by ${rp.author}")
                                            }
                                            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Button(
                                            onClick = { triggerPlaylistImport(rp.shareCode) },
                                            shape = RoundedCornerShape(12.dp),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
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
    } else {
        // ---- Main Sync Dashboard ----
        val myGroupId = identity.groupId
        val groupPeers = remember(peers, myGroupId) {
            if (myGroupId.isNullOrBlank()) emptyList() else peers.filter { it.groupId == myGroupId }
        }
        val nearbyPeers = remember(peers, myGroupId) {
            if (myGroupId.isNullOrBlank()) peers else peers.filter { it.groupId != myGroupId }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("LAN Sync", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { showManualIpDialog = true },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Default.AddLink, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("IP")
                    }
                    Button(
                        onClick = {
                            syncEngine.scanNow()
                            Toast.makeText(context, "Scanning Wi-Fi...", Toast.LENGTH_SHORT).show()
                        },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Scan")
                    }
                }
            }

            // Incoming Group Invites
            incomingInvites.forEach { invite ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Default.GroupAdd, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Invite: ${invite.groupName}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text(
                                    "${invite.fromDeviceName} (${invite.fromHost}) wants to sync",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { syncEngine.declineInvite(invite) },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) { Text("Decline") }
                            Button(
                                onClick = {
                                    scope.launch {
                                        syncEngine.acceptInvite(invite)
                                        Toast.makeText(context, "Joined \"${invite.groupName}\"", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) { Text("Accept") }
                        }
                    }
                }
            }

            // This Device Card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(syncPlatformIcon(identity.platform), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("This Device", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(identity.deviceName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "$localIp:${syncEngine.boundHttpPort}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = { showEditNameDialog = true },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Rename")
                    }
                }
            }

            // Group Card + Group Devices with 5-button remote control
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = if (myGroupId != null) "Group: ${identity.groupName ?: "My Group"}" else "Sync Group",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )

                    if (myGroupId == null) {
                        Text(
                            "Create a group or invite any nearby device on the same Wi-Fi.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = { showCreateOrRenameGroupDialog = true },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.GroupAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Create Group")
                        }
                    } else {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { showCreateOrRenameGroupDialog = true },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) { Text("Rename") }
                            OutlinedButton(
                                onClick = {
                                    syncEngine.leaveGroup()
                                    Toast.makeText(context, "Left group", Toast.LENGTH_SHORT).show()
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Leave")
                            }
                        }

                        if (groupPeers.isEmpty()) {
                            Text(
                                "No other group devices online yet. Invite a nearby device below.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            groupPeers.forEach { peer ->
                                AndroidGroupPeerCard(
                                    peer = peer,
                                    onBrowseLibrary = { openPeerLibrary(peer) },
                                    onSendCommand = { action ->
                                        scope.launch {
                                            val res = syncEngine.sendCommand(peer, action)
                                            if (res.isFailure) {
                                                Toast.makeText(context, "Command failed", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // Nearby Devices
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Nearby Devices (${nearbyPeers.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )

                    if (nearbyPeers.isEmpty()) {
                        Text(
                            "No other Quasar devices found on this Wi-Fi yet. Tap Scan or add a device by IP.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        nearbyPeers.forEach { peer ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(syncPlatformIcon(peer.platform), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(peer.deviceName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "${peer.platform.lowercase().replaceFirstChar { it.uppercase() }} • ${peer.host}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Button(
                                        onClick = {
                                            scope.launch {
                                                val res = syncEngine.invitePeer(peer)
                                                Toast.makeText(
                                                    context,
                                                    if (res.isSuccess) "Invited ${peer.deviceName}" else "Invite failed",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        },
                                        shape = RoundedCornerShape(12.dp)
                                    ) { Text("Invite") }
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
            title = { Text("Device Display Name") },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it.take(40) },
                    label = { Text("Appearing name on Wi-Fi") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        syncEngine.updateDeviceName(nameInput)
                        showEditNameDialog = false
                    },
                    enabled = nameInput.trim().isNotEmpty()
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showEditNameDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showCreateOrRenameGroupDialog) {
        val isEditing = !identity.groupId.isNullOrBlank()
        var groupInput by remember { mutableStateOf(identity.groupName ?: "${identity.deviceName}'s Group") }
        AlertDialog(
            onDismissRequest = { showCreateOrRenameGroupDialog = false },
            title = { Text(if (isEditing) "Rename Group" else "Create Sync Group") },
            text = {
                OutlinedTextField(
                    value = groupInput,
                    onValueChange = { groupInput = it.take(40) },
                    label = { Text("Group name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isEditing) syncEngine.renameGroup(groupInput)
                        else syncEngine.createGroup(groupInput)
                        showCreateOrRenameGroupDialog = false
                    },
                    enabled = groupInput.trim().isNotEmpty()
                ) { Text(if (isEditing) "Save" else "Create") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateOrRenameGroupDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showManualIpDialog) {
        var ipInput by remember { mutableStateOf("") }
        var isConnecting by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showManualIpDialog = false },
            title = { Text("Add Device by IP") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Enter the other device's IP from its Sync tab (e.g. 192.168.1.42).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = ipInput,
                        onValueChange = { ipInput = it },
                        label = { Text("IP address") },
                        singleLine = true,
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
                                Toast.makeText(context, "Found ${res.getOrThrow().deviceName}", Toast.LENGTH_SHORT).show()
                                showManualIpDialog = false
                            } else {
                                Toast.makeText(context, res.exceptionOrNull()?.message ?: "Not found", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    enabled = ipInput.trim().isNotEmpty() && !isConnecting
                ) { Text(if (isConnecting) "Connecting..." else "Connect") }
            },
            dismissButton = {
                TextButton(onClick = { showManualIpDialog = false }) { Text("Cancel") }
            }
        )
    }

    pendingSharedTrack?.let { sharedTrack ->
        SharedSongDetectedDialog(
            sharedTrack = sharedTrack,
            libraryRepository = libraryRepository,
            sourceExtractor = sourceExtractor,
            downloader = downloader,
            playerController = playerController,
            onShowInLibrary = { trackId ->
                pendingSharedTrack = null
                onShowTrackInLibrary(trackId)
            },
            onSearchOnline = { query ->
                pendingSharedTrack = null
                onSearchOnline(query)
            },
            onLibraryUpdated = {
                libraryRefreshTick++
                onLibraryUpdated()
            },
            onDismiss = { pendingSharedTrack = null }
        )
    }

    pendingImportPlan?.let { plan ->
        ImportPlaylistPreviewDialog(
            plan = plan,
            initialName = pendingImportName,
            existingPlaylists = existingPlaylists,
            libraryRepository = libraryRepository,
            sourceExtractor = sourceExtractor,
            playlistImporter = playlistImporter,
            onDismiss = { pendingImportPlan = null },
            onImportStarted = {
                pendingImportPlan = null
                onOpenPlaylistsTab()
            }
        )
    }
}

@Composable
private fun AndroidGroupPeerCard(
    peer: SyncPeer,
    onBrowseLibrary: () -> Unit,
    onSendCommand: (SyncCommandAction) -> Unit
) {
    val pb = peer.playback
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(
            1.dp,
            if (pb.isPlaying) MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(syncPlatformIcon(peer.platform), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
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
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.LibraryMusic, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Library")
                }
            }

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                    Text(
                        pb.trackTitle ?: "Nothing Playing",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        pb.trackArtist ?: "Idle",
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
                IconButton(onClick = { onSendCommand(SyncCommandAction.SHUFFLE) }) {
                    Icon(
                        Icons.Default.Shuffle,
                        contentDescription = "Shuffle",
                        tint = if (pb.shuffleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { onSendCommand(SyncCommandAction.PREVIOUS) }) {
                    Icon(Icons.Default.SkipPrevious, contentDescription = "Previous")
                }
                FilledIconButton(
                    onClick = { onSendCommand(SyncCommandAction.PLAY_PAUSE) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        if (pb.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (pb.isPlaying) "Pause" else "Play"
                    )
                }
                IconButton(onClick = { onSendCommand(SyncCommandAction.NEXT) }) {
                    Icon(Icons.Default.SkipNext, contentDescription = "Next")
                }
                IconButton(onClick = { onSendCommand(SyncCommandAction.REPEAT) }) {
                    val (repIcon, repTint) = when (pb.repeatMode) {
                        1 -> Icons.Default.RepeatOne to MaterialTheme.colorScheme.primary
                        2 -> Icons.Default.Repeat to MaterialTheme.colorScheme.primary
                        else -> Icons.Default.Repeat to MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Icon(repIcon, contentDescription = "Repeat", tint = repTint)
                }
            }
        }
    }
}

private fun syncPlatformIcon(platform: String): ImageVector = when (platform.uppercase()) {
    "ANDROID", "IOS" -> Icons.Default.Smartphone
    "MACOS" -> Icons.Default.LaptopMac
    else -> Icons.Default.Computer
}
