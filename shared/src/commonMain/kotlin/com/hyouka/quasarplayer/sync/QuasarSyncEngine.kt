package com.hyouka.quasarplayer.sync

import com.hyouka.quasarplayer.data.PlaylistShareCodec
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class UdpBeaconPayload(
    val magic: String = "QUASAR_SYNC_V1",
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val httpPort: Int,
    val groupId: String? = null,
    val groupName: String? = null,
    val groupJoinedAtMs: Long = 0L,
    val playback: SyncPlaybackSnapshot = SyncPlaybackSnapshot(),
    val sleep: SyncSleepState = SyncSleepState()
)

@Serializable
private data class SleepSyncPayload(
    val groupId: String,
    val fromDeviceId: String,
    val fromGroupJoinedAtMs: Long = 0L,
    val sleep: SyncSleepState
)

@Serializable
private data class InviteRequestPayload(
    val groupId: String,
    val groupName: String,
    val fromDeviceId: String,
    val fromDeviceName: String,
    val fromHost: String,
    val fromPort: Int
)

@Serializable
private data class InviteResponsePayload(
    val groupId: String,
    val accepted: Boolean,
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val host: String,
    val port: Int
)

@Serializable
private data class CommandRequestPayload(
    val groupId: String,
    val action: String
)

/**
 * Multiplatform LAN Wi-Fi Sync engine shared identically across Android, Desktop (Win/Mac/Linux), and iOS.
 * Handles UDP broadcast discovery, embedded HTTP/JSON control server, group invitations,
 * remote 5-button playback control, and peer library/playlist browsing via QTR1/QPL2 share codes.
 */
class QuasarSyncEngine(
    initialIdentity: SyncIdentity,
    private val bridge: SyncHostBridge,
    private val preferredHttpPort: Int = DEFAULT_HTTP_PORT,
    private val udpPort: Int = DEFAULT_UDP_PORT
) {
    companion object {
        const val DEFAULT_UDP_PORT = 41827
        const val DEFAULT_HTTP_PORT = 41828
        private const val BEACON_MAGIC = "QUASAR_SYNC_V1"
        private const val PEER_TIMEOUT_MS = 18_000L

        fun detectLocalIpAddress(): String = detectPlatformLocalIpAddress()

        fun detectDefaultDesktopName(): String = detectPlatformDefaultDeviceName()

        /**
         * Pure deterministic conflict resolver for Group Sleep Mode Sync:
         * 1. Explicit post-join changes (`revision > 0`) always propagate across the group
         *    (higher revision wins; tie-break by `updatedAtMs`, then `updatedByDeviceId`).
         * 2. If a brand-new member joins AFTER the group previously turned sleep mode OFF,
         *    and that new member has an active sleep timer, the group adopts it (bumping revision).
         * 3. On initial join (`revision == 0` on both):
         *    - If only one device has an active sleep timer, all devices adopt it.
         *    - If multiple devices have sleep mode ON, the one that joined the group first
         *      (`smaller groupJoinedAtMs`) wins.
         *
         * Returns the new local [SyncSleepState] if local should change (or bump revision),
         * or `null` if local already holds the winning state.
         */
        fun resolveGroupSleepState(
            local: SyncSleepState,
            peer: SyncSleepState,
            localJoinedAtMs: Long,
            peerJoinedAtMs: Long,
            localDeviceId: String,
            peerDeviceId: String,
            nowMs: Long
        ): SyncSleepState? {
            val localActive = local.enabled && local.endTimestampMs > nowMs
            val peerActive = peer.enabled && peer.endTimestampMs > nowMs
            val localOriginJoined = if (local.sourceJoinedAtMs > 0L) local.sourceJoinedAtMs else localJoinedAtMs
            val peerOriginJoined = if (peer.sourceJoinedAtMs > 0L) peer.sourceJoinedAtMs else peerJoinedAtMs

            // Case 1: Peer has a strictly newer explicit group edit
            if (peer.revision > local.revision) {
                if (!peerActive && localActive && local.revision == 0L && localJoinedAtMs > peer.updatedAtMs) {
                    // Local just joined AFTER the group turned sleep off, and local has an active sleep timer
                    return SyncSleepState(
                        enabled = true,
                        endTimestampMs = local.endTimestampMs,
                        revision = peer.revision + 1L,
                        updatedAtMs = nowMs,
                        updatedByDeviceId = localDeviceId,
                        sourceJoinedAtMs = localOriginJoined
                    )
                }
                val adopted = peer.copy(
                    enabled = peerActive,
                    endTimestampMs = if (peerActive) peer.endTimestampMs else 0L,
                    sourceJoinedAtMs = peerOriginJoined
                )
                return if (adopted == local) null else adopted
            }

            // Case 2: Local has a strictly newer explicit group edit
            if (local.revision > peer.revision) {
                if (!localActive && peerActive && peer.revision == 0L && peerJoinedAtMs > local.updatedAtMs) {
                    // Peer just joined AFTER the group turned sleep off, and peer has an active sleep timer
                    return SyncSleepState(
                        enabled = true,
                        endTimestampMs = peer.endTimestampMs,
                        revision = local.revision + 1L,
                        updatedAtMs = nowMs,
                        updatedByDeviceId = peerDeviceId,
                        sourceJoinedAtMs = peerOriginJoined
                    )
                }
                return null
            }

            // Case 3: Equal revisions
            if (peer.revision > 0L) {
                // Tie-break simultaneous explicit group edits
                val peerWins = peer.updatedAtMs > local.updatedAtMs ||
                    (peer.updatedAtMs == local.updatedAtMs && peer.updatedByDeviceId > local.updatedByDeviceId)
                if (!peerWins) return null
                val adopted = peer.copy(
                    enabled = peerActive,
                    endTimestampMs = if (peerActive) peer.endTimestampMs else 0L,
                    sourceJoinedAtMs = peerOriginJoined
                )
                return if (adopted == local) null else adopted
            }

            // Case 4: Both at revision 0 (initial join / pre-group sleep states)
            if (!peerActive) return null
            if (!localActive) {
                return SyncSleepState(
                    enabled = true,
                    endTimestampMs = peer.endTimestampMs,
                    revision = 0L,
                    updatedAtMs = peer.updatedAtMs,
                    updatedByDeviceId = peer.updatedByDeviceId,
                    sourceJoinedAtMs = peerOriginJoined
                )
            }

            // Both have active sleep mode ON -> device that joined the group first wins!
            val peerJoinedEarlier = peerOriginJoined > 0L && (
                localOriginJoined <= 0L ||
                    peerOriginJoined < localOriginJoined ||
                    (peerOriginJoined == localOriginJoined && peerDeviceId < localDeviceId)
                )
            if (!peerJoinedEarlier) return null
            val adopted = SyncSleepState(
                enabled = true,
                endTimestampMs = peer.endTimestampMs,
                revision = 0L,
                updatedAtMs = peer.updatedAtMs,
                updatedByDeviceId = peer.updatedByDeviceId,
                sourceJoinedAtMs = peerOriginJoined
            )
            return if (adopted == local) null else adopted
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val ioDispatcher = syncIoDispatcher()
    private val httpClient: HttpClient = createSyncHttpClient()
    private val platformServer: SyncPlatformServer = createSyncPlatformServer()

    private val _identity = MutableStateFlow(initialIdentity)
    val identity: StateFlow<SyncIdentity> = _identity.asStateFlow()

    private val _peerMap = MutableStateFlow<Map<String, SyncPeer>>(emptyMap())
    private val _manualPeerKeys = MutableStateFlow<Set<String>>(emptySet())

    private val _peers = MutableStateFlow<List<SyncPeer>>(emptyList())
    val peers: StateFlow<List<SyncPeer>> = _peers.asStateFlow()

    private val _incomingInvites = MutableStateFlow<List<SyncGroupInvite>>(emptyList())
    val incomingInvites: StateFlow<List<SyncGroupInvite>> = _incomingInvites.asStateFlow()

    private val _localIp = MutableStateFlow(detectLocalIpAddress())
    val localIp: StateFlow<String> = _localIp.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _sleepState = MutableStateFlow(SyncSleepState())
    val sleepState: StateFlow<SyncSleepState> = _sleepState.asStateFlow()

    val boundHttpPort: Int
        get() = platformServer.boundHttpPort.takeIf { it > 0 } ?: preferredHttpPort

    private var scope: CoroutineScope? = null
    private var periodicJob: Job? = null

    fun start() {
        if (_isRunning.value) return
        _isRunning.value = true
        _localIp.value = detectLocalIpAddress()
        refreshLocalSleepFromBridge()

        val engineScope = CoroutineScope(SupervisorJob() + ioDispatcher)
        scope = engineScope

        platformServer.start(
            preferredHttpPort = preferredHttpPort,
            udpPort = udpPort,
            onHttpRequest = { method, path, query, body, remoteIp ->
                routeRequest(method, path, query, body, remoteIp)
            },
            onUdpBeacon = { payloadText, senderHost ->
                handleUdpBeacon(payloadText, senderHost)
            }
        )

        periodicJob = engineScope.launch {
            var tick = 0
            while (isActive && _isRunning.value) {
                try {
                    if (tick % 4 == 0) {
                        _localIp.value = detectLocalIpAddress()
                    }
                    sendUdpBeacon()
                    refreshGroupAndManualPeers()
                    pruneStalePeers()
                } catch (_: Exception) {}
                tick++
                delay(2200L)
            }
        }
    }

    fun stop() {
        if (!_isRunning.value) return
        _isRunning.value = false
        periodicJob?.cancel()
        periodicJob = null
        scope?.cancel()
        scope = null
        platformServer.stop()
    }

    fun scanNow() {
        val s = scope ?: return
        s.launch(ioDispatcher) {
            _localIp.value = detectLocalIpAddress()
            sendUdpBeacon()
            delay(180L)
            sendUdpBeacon()
            refreshGroupAndManualPeers()
        }
    }

    fun updateDeviceName(newName: String) {
        val clean = newName.trim().take(40).ifEmpty { return }
        val updated = _identity.value.copy(deviceName = clean)
        _identity.value = updated
        bridge.onIdentityChanged(updated)
        scanNow()
    }

    fun createGroup(name: String) {
        val clean = name.trim().take(40).ifEmpty { "${_identity.value.deviceName}'s Group" }
        val now = syncCurrentTimeMillis()
        val updated = _identity.value.copy(
            groupId = syncRandomId(12),
            groupName = clean,
            groupJoinedAtMs = now
        )
        _identity.value = updated
        resetLocalSleepForNewGroup(now)
        bridge.onIdentityChanged(updated)
        scanNow()
    }

    fun renameGroup(newName: String) {
        val cur = _identity.value
        if (cur.groupId.isNullOrBlank()) return
        val clean = newName.trim().take(40).ifEmpty { return }
        val updated = cur.copy(groupName = clean)
        _identity.value = updated
        bridge.onIdentityChanged(updated)
        scanNow()
    }

    fun leaveGroup() {
        val updated = _identity.value.copy(groupId = null, groupName = null, groupJoinedAtMs = 0L)
        _identity.value = updated
        resetLocalSleepForNewGroup(0L)
        bridge.onIdentityChanged(updated)
        scanNow()
    }

    /**
     * Called by the host platform whenever the local user turns Sleep Mode on/off or changes its end time.
     * Idempotent: ignores values that already match the current synced sleep state so applying a
     * remote sleep update never creates an echo loop.
     */
    fun notifyLocalSleepModeChanged(enabled: Boolean, endTimestampMs: Long) {
        val now = syncCurrentTimeMillis()
        val effectiveEnabled = enabled && endTimestampMs > now
        val effectiveEnd = if (effectiveEnabled) endTimestampMs else 0L
        val prev = _sleepState.value
        if (prev.enabled == effectiveEnabled && prev.endTimestampMs == effectiveEnd) {
            return
        }
        val cur = _identity.value
        val inGroup = !cur.groupId.isNullOrBlank()
        val nextRevision = if (inGroup) prev.revision + 1L else 0L
        val next = SyncSleepState(
            enabled = effectiveEnabled,
            endTimestampMs = effectiveEnd,
            revision = nextRevision,
            updatedAtMs = now,
            updatedByDeviceId = cur.deviceId,
            sourceJoinedAtMs = if (inGroup) cur.groupJoinedAtMs else 0L
        )
        _sleepState.value = next
        if (inGroup) {
            broadcastSleepStateToGroup(next)
        }
    }

    private fun refreshLocalSleepFromBridge() {
        val now = syncCurrentTimeMillis()
        val enabled = try { bridge.getSleepEnabled() } catch (_: Exception) { false }
        val endMs = try { bridge.getSleepEndTimestampMs() } catch (_: Exception) { 0L }
        val active = enabled && endMs > now
        val cur = _sleepState.value
        if (cur.enabled != active || cur.endTimestampMs != (if (active) endMs else 0L)) {
            val id = _identity.value
            _sleepState.value = cur.copy(
                enabled = active,
                endTimestampMs = if (active) endMs else 0L,
                sourceJoinedAtMs = if (cur.sourceJoinedAtMs > 0L) cur.sourceJoinedAtMs else id.groupJoinedAtMs
            )
        }
    }

    private fun resetLocalSleepForNewGroup(joinedAtMs: Long) {
        val now = syncCurrentTimeMillis()
        val enabled = try { bridge.getSleepEnabled() } catch (_: Exception) { false }
        val endMs = try { bridge.getSleepEndTimestampMs() } catch (_: Exception) { 0L }
        val active = enabled && endMs > now
        _sleepState.value = SyncSleepState(
            enabled = active,
            endTimestampMs = if (active) endMs else 0L,
            revision = 0L,
            updatedAtMs = 0L,
            updatedByDeviceId = _identity.value.deviceId,
            sourceJoinedAtMs = joinedAtMs
        )
    }

    private fun broadcastSleepStateToGroup(state: SyncSleepState) {
        val s = scope ?: return
        val cur = _identity.value
        val groupId = cur.groupId ?: return
        val payload = SleepSyncPayload(
            groupId = groupId,
            fromDeviceId = cur.deviceId,
            fromGroupJoinedAtMs = cur.groupJoinedAtMs,
            sleep = state
        )
        val encoded = json.encodeToString(payload)
        s.launch(ioDispatcher) {
            try { sendUdpBeacon() } catch (_: Exception) {}
            val targets = _peerMap.value.values.filter { it.groupId == groupId }
            for (peer in targets) {
                try {
                    httpClient.post("http://${peer.host}:${peer.port}/sync/sleep") {
                        contentType(ContentType.Application.Json)
                        setBody(encoded)
                    }
                } catch (_: Exception) {}
            }
        }
    }

    private fun reconcileSleepWithPeer(peer: SyncPeer) {
        val cur = _identity.value
        val myGroup = cur.groupId
        if (myGroup.isNullOrBlank() || peer.groupId != myGroup) return
        refreshLocalSleepFromBridge()
        val now = syncCurrentTimeMillis()
        val local = _sleepState.value
        val resolved = resolveGroupSleepState(
            local = local,
            peer = peer.sleep,
            localJoinedAtMs = cur.groupJoinedAtMs,
            peerJoinedAtMs = peer.groupJoinedAtMs,
            localDeviceId = cur.deviceId,
            peerDeviceId = peer.deviceId,
            nowMs = now
        ) ?: return

        val stateChanged = resolved.enabled != local.enabled || resolved.endTimestampMs != local.endTimestampMs
        _sleepState.value = resolved
        if (stateChanged) {
            try {
                bridge.applySyncedSleepState(resolved.enabled, resolved.endTimestampMs)
            } catch (_: Exception) {}
        }
        if (resolved.revision > peer.sleep.revision) {
            broadcastSleepStateToGroup(resolved)
        }
    }

    suspend fun invitePeer(peer: SyncPeer): Result<Unit> = withContext(ioDispatcher) {
        var cur = _identity.value
        if (cur.groupId.isNullOrBlank()) {
            createGroup("${cur.deviceName}'s Group")
            cur = _identity.value
        }
        val groupId = cur.groupId ?: return@withContext Result.failure(IllegalStateException("No active group"))
        val groupName = cur.groupName ?: "${cur.deviceName}'s Group"

        val payload = InviteRequestPayload(
            groupId = groupId,
            groupName = groupName,
            fromDeviceId = cur.deviceId,
            fromDeviceName = cur.deviceName,
            fromHost = _localIp.value,
            fromPort = boundHttpPort
        )
        val url = "http://${peer.host}:${peer.port}/sync/invite"
        try {
            val res = httpClient.post(url) {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(payload))
            }
            if (res.status.isSuccess()) Result.success(Unit)
            else Result.failure(IllegalStateException("Invite failed (HTTP ${res.status.value})"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun acceptInvite(invite: SyncGroupInvite): Result<Unit> = withContext(ioDispatcher) {
        val now = syncCurrentTimeMillis()
        val cur = _identity.value.copy(
            groupId = invite.groupId,
            groupName = invite.groupName,
            groupJoinedAtMs = now
        )
        _identity.value = cur
        resetLocalSleepForNewGroup(now)
        bridge.onIdentityChanged(cur)
        _incomingInvites.update { list ->
            list.filterNot { it.groupId == invite.groupId && it.fromDeviceId == invite.fromDeviceId }
        }

        val resp = InviteResponsePayload(
            groupId = invite.groupId,
            accepted = true,
            deviceId = cur.deviceId,
            deviceName = cur.deviceName,
            platform = cur.platform,
            host = _localIp.value,
            port = boundHttpPort
        )
        try {
            httpClient.post("http://${invite.fromHost}:${invite.fromPort}/sync/invite-response") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(resp))
            }
        } catch (_: Exception) {}

        pingAndRegisterPeer(invite.fromHost, invite.fromPort)
        scanNow()
        Result.success(Unit)
    }

    fun declineInvite(invite: SyncGroupInvite) {
        _incomingInvites.update { list ->
            list.filterNot { it.groupId == invite.groupId && it.fromDeviceId == invite.fromDeviceId }
        }
        scope?.launch(ioDispatcher) {
            val cur = _identity.value
            val resp = InviteResponsePayload(
                groupId = invite.groupId,
                accepted = false,
                deviceId = cur.deviceId,
                deviceName = cur.deviceName,
                platform = cur.platform,
                host = _localIp.value,
                port = boundHttpPort
            )
            try {
                httpClient.post("http://${invite.fromHost}:${invite.fromPort}/sync/invite-response") {
                    contentType(ContentType.Application.Json)
                    setBody(json.encodeToString(resp))
                }
            } catch (_: Exception) {}
        }
    }

    suspend fun addManualPeer(rawAddress: String): Result<SyncPeer> = withContext(ioDispatcher) {
        val trimmed = rawAddress.trim().removePrefix("http://").removePrefix("https://").substringBefore("/")
        if (trimmed.isBlank()) return@withContext Result.failure(IllegalArgumentException("Enter an IP address"))
        val parts = trimmed.split(':')
        val host = parts[0].trim()
        val port = parts.getOrNull(1)?.toIntOrNull() ?: DEFAULT_HTTP_PORT
        val peer = pingAndRegisterPeer(host, port, isManual = true)
            ?: return@withContext Result.failure(IllegalStateException("Could not reach Quasar Player at $host:$port"))
        Result.success(peer)
    }

    suspend fun sendCommand(peer: SyncPeer, action: SyncCommandAction): Result<SyncPlaybackSnapshot> =
        withContext(ioDispatcher) {
            val groupId = _identity.value.groupId
                ?: return@withContext Result.failure(IllegalStateException("Join a group first to control devices"))
            val body = json.encodeToString(CommandRequestPayload(groupId = groupId, action = action.name))
            try {
                val res = httpClient.post("http://${peer.host}:${peer.port}/sync/command") {
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
                if (!res.status.isSuccess()) {
                    return@withContext Result.failure(IllegalStateException("Command rejected (HTTP ${res.status.value})"))
                }
                val respText = res.bodyAsText()
                val snapshot = try {
                    json.decodeFromString<SyncPlaybackSnapshot>(respText)
                } catch (_: Exception) {
                    null
                } ?: peer.playback
                upsertPeer(
                    peer.copy(
                        playback = snapshot,
                        lastSeenMs = syncCurrentTimeMillis()
                    )
                )
                Result.success(snapshot)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun pauseAllOtherGroupDevices(): Int = withContext(ioDispatcher) {
        val myGroup = _identity.value.groupId ?: return@withContext 0
        val targets = _peerMap.value.values.filter { it.groupId == myGroup && it.playback.isPlaying }
        var paused = 0
        for (peer in targets) {
            if (sendCommand(peer, SyncCommandAction.PAUSE).isSuccess) paused++
        }
        paused
    }

    suspend fun fetchPeerLibrary(peer: SyncPeer): Result<SyncRemoteLibrary> = withContext(ioDispatcher) {
        val groupId = _identity.value.groupId
            ?: return@withContext Result.failure(IllegalStateException("You must be in the same group to view library"))
        try {
            val res = httpClient.get("http://${peer.host}:${peer.port}/sync/library?groupId=$groupId")
            if (!res.status.isSuccess()) {
                return@withContext Result.failure(IllegalStateException("Access denied or unavailable (HTTP ${res.status.value})"))
            }
            val body = res.bodyAsText()
            if (body.isBlank()) {
                return@withContext Result.failure(IllegalStateException("Empty response"))
            }
            val lib = json.decodeFromString<SyncRemoteLibrary>(body)
            Result.success(lib)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ---- Internal Protocol Routing ----

    private suspend fun routeRequest(
        method: String,
        path: String,
        query: Map<String, String>,
        body: String,
        remoteIp: String
    ): Pair<Int, String> {
        val cur = _identity.value
        return when {
            method == "GET" && path == "/sync/ping" -> {
                refreshLocalSleepFromBridge()
                val selfPeer = SyncPeer(
                    deviceId = cur.deviceId,
                    deviceName = cur.deviceName,
                    platform = cur.platform,
                    host = _localIp.value,
                    port = boundHttpPort,
                    groupId = cur.groupId,
                    groupName = cur.groupName,
                    groupJoinedAtMs = cur.groupJoinedAtMs,
                    playback = bridge.getPlaybackSnapshot(),
                    sleep = _sleepState.value,
                    lastSeenMs = syncCurrentTimeMillis()
                )
                200 to json.encodeToString(selfPeer)
            }

            method == "POST" && path == "/sync/sleep" -> {
                val req = try { json.decodeFromString<SleepSyncPayload>(body) } catch (_: Exception) { null }
                    ?: return 400 to """{"error":"invalid_sleep"}"""
                if (cur.groupId.isNullOrBlank() || req.groupId != cur.groupId) {
                    return 403 to """{"error":"not_in_group"}"""
                }
                if (req.fromDeviceId != cur.deviceId) {
                    val syntheticPeer = SyncPeer(
                        deviceId = req.fromDeviceId,
                        deviceName = req.fromDeviceId,
                        platform = "",
                        host = remoteIp,
                        port = DEFAULT_HTTP_PORT,
                        groupId = req.groupId,
                        groupName = cur.groupName,
                        groupJoinedAtMs = req.fromGroupJoinedAtMs,
                        sleep = req.sleep,
                        lastSeenMs = syncCurrentTimeMillis()
                    )
                    reconcileSleepWithPeer(syntheticPeer)
                }
                200 to json.encodeToString(_sleepState.value)
            }

            method == "POST" && path == "/sync/invite" -> {
                val req = try { json.decodeFromString<InviteRequestPayload>(body) } catch (_: Exception) { null }
                    ?: return 400 to """{"error":"invalid_invite"}"""
                if (req.fromDeviceId == cur.deviceId) return 200 to """{"ok":true}"""

                val resolvedHost = if (req.fromHost.isBlank() || req.fromHost == "127.0.0.1") remoteIp else req.fromHost
                val invite = SyncGroupInvite(
                    groupId = req.groupId,
                    groupName = req.groupName,
                    fromDeviceId = req.fromDeviceId,
                    fromDeviceName = req.fromDeviceName,
                    fromHost = resolvedHost,
                    fromPort = req.fromPort,
                    receivedAtMs = syncCurrentTimeMillis()
                )
                _incomingInvites.update { list ->
                    (list.filterNot { it.groupId == invite.groupId && it.fromDeviceId == invite.fromDeviceId } + invite)
                }
                scope?.launch(ioDispatcher) { pingAndRegisterPeer(resolvedHost, req.fromPort) }
                200 to """{"ok":true}"""
            }

            method == "POST" && path == "/sync/invite-response" -> {
                val resp = try { json.decodeFromString<InviteResponsePayload>(body) } catch (_: Exception) { null }
                    ?: return 400 to """{"error":"invalid_response"}"""
                if (resp.accepted && resp.groupId == cur.groupId) {
                    val resolvedHost = if (resp.host.isBlank() || resp.host == "127.0.0.1") remoteIp else resp.host
                    scope?.launch(ioDispatcher) { pingAndRegisterPeer(resolvedHost, resp.port) }
                }
                200 to """{"ok":true}"""
            }

            method == "POST" && path == "/sync/command" -> {
                val cmd = try { json.decodeFromString<CommandRequestPayload>(body) } catch (_: Exception) { null }
                    ?: return 400 to """{"error":"invalid_command"}"""
                if (cur.groupId.isNullOrBlank() || cmd.groupId != cur.groupId) {
                    return 403 to """{"error":"not_in_group"}"""
                }
                val action = try { SyncCommandAction.valueOf(cmd.action) } catch (_: Exception) { null }
                    ?: return 400 to """{"error":"unknown_action"}"""
                bridge.executeCommand(action)
                delay(60L)
                200 to json.encodeToString(bridge.getPlaybackSnapshot())
            }

            method == "GET" && path == "/sync/library" -> {
                val reqGroupId = query["groupId"]
                if (cur.groupId.isNullOrBlank() || reqGroupId != cur.groupId) {
                    return 403 to """{"error":"not_in_group"}"""
                }
                val localTracks = bridge.getLocalTracks()
                val tracksById = localTracks.associateBy { it.id }
                val remoteTracks = localTracks.map { track ->
                    val encoded = PlaylistShareCodec.encodeTrack(track) { bridge.readTrackPurl(it) }
                    SyncRemoteTrack(
                        id = track.id,
                        title = track.title,
                        artist = track.artist,
                        durationMs = track.durationMs,
                        shareCode = encoded.code,
                        isDownloadable = encoded.isDownloadable
                    )
                }
                val remotePlaylists = bridge.getLocalPlaylists().map { pl ->
                    val plTracks = pl.trackIds.mapNotNull { tracksById[it] }
                    val encoded = PlaylistShareCodec.encode(
                        playlistName = pl.name,
                        tracks = plTracks,
                        author = pl.author,
                        note = pl.note,
                        readPurl = { bridge.readTrackPurl(it) }
                    )
                    SyncRemotePlaylist(
                        name = pl.name,
                        author = pl.author,
                        note = pl.note,
                        trackCount = plTracks.size,
                        totalDurationMs = plTracks.sumOf { it.durationMs },
                        shareCode = encoded.code
                    )
                }
                val payload = SyncRemoteLibrary(
                    deviceId = cur.deviceId,
                    deviceName = cur.deviceName,
                    tracks = remoteTracks,
                    playlists = remotePlaylists
                )
                200 to json.encodeToString(payload)
            }

            else -> 404 to """{"error":"not_found"}"""
        }
    }

    private fun handleUdpBeacon(text: String, senderHost: String) {
        val beacon = try {
            json.decodeFromString<UdpBeaconPayload>(text)
        } catch (_: Exception) {
            null
        } ?: return
        if (beacon.magic != BEACON_MAGIC) return
        if (beacon.deviceId == _identity.value.deviceId) return

        val peer = SyncPeer(
            deviceId = beacon.deviceId,
            deviceName = beacon.deviceName,
            platform = beacon.platform,
            host = senderHost,
            port = beacon.httpPort,
            groupId = beacon.groupId,
            groupName = beacon.groupName,
            groupJoinedAtMs = beacon.groupJoinedAtMs,
            playback = beacon.playback,
            sleep = beacon.sleep,
            lastSeenMs = syncCurrentTimeMillis()
        )
        upsertPeer(peer)
    }

    private fun sendUdpBeacon() {
        val cur = _identity.value
        refreshLocalSleepFromBridge()
        val payload = UdpBeaconPayload(
            deviceId = cur.deviceId,
            deviceName = cur.deviceName,
            platform = cur.platform,
            httpPort = boundHttpPort,
            groupId = cur.groupId,
            groupName = cur.groupName,
            groupJoinedAtMs = cur.groupJoinedAtMs,
            playback = bridge.getPlaybackSnapshot(),
            sleep = _sleepState.value
        )
        platformServer.sendUdpBroadcast(json.encodeToString(payload), udpPort)
    }

    private suspend fun refreshGroupAndManualPeers() {
        val myGroup = _identity.value.groupId
        val manuals = _manualPeerKeys.value
        val snapshotPeers = _peerMap.value.values.filter {
            (!myGroup.isNullOrBlank() && it.groupId == myGroup) ||
                manuals.contains("${it.host}:${it.port}")
        }
        for (p in snapshotPeers) {
            pingAndRegisterPeer(p.host, p.port, isManual = manuals.contains("${p.host}:${p.port}"))
        }
    }

    private suspend fun pingAndRegisterPeer(host: String, port: Int, isManual: Boolean = false): SyncPeer? {
        return try {
            val res = httpClient.get("http://$host:$port/sync/ping")
            if (!res.status.isSuccess()) return null
            val body = res.bodyAsText()
            if (body.isBlank()) return null
            val parsed = json.decodeFromString<SyncPeer>(body)
            if (parsed.deviceId == _identity.value.deviceId) return null
            val normalized = parsed.copy(
                host = host,
                port = port,
                lastSeenMs = syncCurrentTimeMillis()
            )
            if (isManual) {
                _manualPeerKeys.update { it + "$host:$port" }
            }
            upsertPeer(normalized)
            normalized
        } catch (_: Exception) {
            null
        }
    }

    private fun upsertPeer(peer: SyncPeer) {
        _peerMap.update { it + (peer.deviceId to peer) }
        publishPeers()
        reconcileSleepWithPeer(peer)
    }

    private fun pruneStalePeers() {
        val now = syncCurrentTimeMillis()
        val cur = _peerMap.value
        val filtered = cur.filterValues { now - it.lastSeenMs <= PEER_TIMEOUT_MS }
        if (filtered.size != cur.size) {
            _peerMap.value = filtered
            publishPeers()
        }
    }

    private fun publishPeers() {
        val myGroup = _identity.value.groupId
        val sorted = _peerMap.value.values.sortedWith(
            compareByDescending<SyncPeer> { !myGroup.isNullOrBlank() && it.groupId == myGroup }
                .thenBy { it.deviceName.lowercase() }
        )
        _peers.value = sorted
    }
}
