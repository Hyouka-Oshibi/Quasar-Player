package com.hyouka.quasarplayer.sync

import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private data class UdpBeaconPayload(
    val magic: String = "QUASAR_SYNC_V1",
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val httpPort: Int,
    val groupId: String? = null,
    val groupName: String? = null,
    val playback: SyncPlaybackSnapshot = SyncPlaybackSnapshot()
)

private data class InviteRequestPayload(
    val groupId: String,
    val groupName: String,
    val fromDeviceId: String,
    val fromDeviceName: String,
    val fromHost: String,
    val fromPort: Int
)

private data class InviteResponsePayload(
    val groupId: String,
    val accepted: Boolean,
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val host: String,
    val port: Int
)

private data class CommandRequestPayload(
    val groupId: String,
    val action: String
)

/**
 * Pure-JVM LAN Wi-Fi Sync engine shared identically between Android (phone/tablet) and Desktop (Win/Mac/Linux).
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

        fun detectLocalIpAddress(): String {
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                var fallback: String? = null
                for (ni in interfaces) {
                    if (!ni.isUp || ni.isLoopback || ni.isVirtual) continue
                    val name = ni.name.lowercase()
                    val isLikelyVirtual = name.contains("docker") || name.contains("veth") ||
                        name.contains("vbox") || name.contains("vmware") || name.contains("wsl")
                    for (addr in ni.inetAddresses.toList()) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                            val ip = addr.hostAddress ?: continue
                            if (!isLikelyVirtual && addr.isSiteLocalAddress) return ip
                            if (fallback == null) fallback = ip
                        }
                    }
                }
                if (fallback != null) return fallback
            } catch (_: Exception) {}
            return "127.0.0.1"
        }

        fun detectDefaultDesktopName(): String {
            val envComputer = System.getenv("COMPUTERNAME")?.trim()?.ifEmpty { null }
            if (envComputer != null) return envComputer
            val host = try {
                InetAddress.getLocalHost().hostName?.trim()?.ifEmpty { null }
            } catch (_: Exception) {
                null
            }
            if (host != null && !host.equals("localhost", ignoreCase = true)) return host
            val user = System.getProperty("user.name")?.trim()?.ifEmpty { null }
            return user ?: "Quasar Desktop"
        }
    }

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val beaconAdapter = moshi.adapter(UdpBeaconPayload::class.java)
    private val peerAdapter = moshi.adapter(SyncPeer::class.java)
    private val inviteAdapter = moshi.adapter(InviteRequestPayload::class.java)
    private val inviteRespAdapter = moshi.adapter(InviteResponsePayload::class.java)
    private val cmdAdapter = moshi.adapter(CommandRequestPayload::class.java)
    private val playbackAdapter = moshi.adapter(SyncPlaybackSnapshot::class.java)
    private val libraryAdapter = moshi.adapter(SyncRemoteLibrary::class.java)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val _identity = MutableStateFlow(initialIdentity)
    val identity: StateFlow<SyncIdentity> = _identity.asStateFlow()

    private val peerMap = ConcurrentHashMap<String, SyncPeer>()
    private val manualPeerKeys = ConcurrentHashMap.newKeySet<String>()

    private val _peers = MutableStateFlow<List<SyncPeer>>(emptyList())
    val peers: StateFlow<List<SyncPeer>> = _peers.asStateFlow()

    private val _incomingInvites = MutableStateFlow<List<SyncGroupInvite>>(emptyList())
    val incomingInvites: StateFlow<List<SyncGroupInvite>> = _incomingInvites.asStateFlow()

    private val _localIp = MutableStateFlow(detectLocalIpAddress())
    val localIp: StateFlow<String> = _localIp.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    @Volatile
    var boundHttpPort: Int = preferredHttpPort
        private set

    private var scope: CoroutineScope? = null
    private var serverSocket: ServerSocket? = null
    private var udpListenSocket: DatagramSocket? = null
    private var httpThread: Thread? = null
    private var udpThread: Thread? = null
    private var periodicJob: Job? = null

    @Synchronized
    fun start() {
        if (_isRunning.value) return
        _isRunning.value = true
        _localIp.value = detectLocalIpAddress()

        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = engineScope

        startHttpServer()
        startUdpListener()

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

    @Synchronized
    fun stop() {
        if (!_isRunning.value) return
        _isRunning.value = false
        periodicJob?.cancel()
        periodicJob = null
        scope?.cancel()
        scope = null
        try { serverSocket?.close() } catch (_: Exception) {}
        try { udpListenSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        udpListenSocket = null
    }

    fun scanNow() {
        val s = scope ?: return
        s.launch(Dispatchers.IO) {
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
        val updated = _identity.value.copy(
            groupId = UUID.randomUUID().toString().take(12),
            groupName = clean
        )
        _identity.value = updated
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
        val updated = _identity.value.copy(groupId = null, groupName = null)
        _identity.value = updated
        bridge.onIdentityChanged(updated)
        scanNow()
    }

    suspend fun invitePeer(peer: SyncPeer): Result<Unit> = withContext(Dispatchers.IO) {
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
            val req = Request.Builder()
                .url(url)
                .post(inviteAdapter.toJson(payload).toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { res ->
                if (res.isSuccessful) Result.success(Unit)
                else Result.failure(IllegalStateException("Invite failed (HTTP ${res.code})"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun acceptInvite(invite: SyncGroupInvite): Result<Unit> = withContext(Dispatchers.IO) {
        val cur = _identity.value.copy(
            groupId = invite.groupId,
            groupName = invite.groupName
        )
        _identity.value = cur
        bridge.onIdentityChanged(cur)
        _incomingInvites.update { list -> list.filterNot { it.groupId == invite.groupId && it.fromDeviceId == invite.fromDeviceId } }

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
            val req = Request.Builder()
                .url("http://${invite.fromHost}:${invite.fromPort}/sync/invite-response")
                .post(inviteRespAdapter.toJson(resp).toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().close()
        } catch (_: Exception) {}

        // Immediately ping the inviter so they appear in our group list right away
        pingAndRegisterPeer(invite.fromHost, invite.fromPort)
        scanNow()
        Result.success(Unit)
    }

    fun declineInvite(invite: SyncGroupInvite) {
        _incomingInvites.update { list ->
            list.filterNot { it.groupId == invite.groupId && it.fromDeviceId == invite.fromDeviceId }
        }
        scope?.launch(Dispatchers.IO) {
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
                val req = Request.Builder()
                    .url("http://${invite.fromHost}:${invite.fromPort}/sync/invite-response")
                    .post(inviteRespAdapter.toJson(resp).toRequestBody(jsonMediaType))
                    .build()
                httpClient.newCall(req).execute().close()
            } catch (_: Exception) {}
        }
    }

    suspend fun addManualPeer(rawAddress: String): Result<SyncPeer> = withContext(Dispatchers.IO) {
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
        withContext(Dispatchers.IO) {
            val groupId = _identity.value.groupId
                ?: return@withContext Result.failure(IllegalStateException("Join a group first to control devices"))
            val body = cmdAdapter.toJson(CommandRequestPayload(groupId = groupId, action = action.name))
            try {
                val req = Request.Builder()
                    .url("http://${peer.host}:${peer.port}/sync/command")
                    .post(body.toRequestBody(jsonMediaType))
                    .build()
                httpClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) {
                        return@withContext Result.failure(IllegalStateException("Command rejected (HTTP ${res.code})"))
                    }
                    val respText = res.body?.string().orEmpty()
                    val snapshot = try {
                        playbackAdapter.fromJson(respText)
                    } catch (_: Exception) {
                        null
                    } ?: peer.playback
                    peerMap[peer.deviceId] = peer.copy(
                        playback = snapshot,
                        lastSeenMs = System.currentTimeMillis()
                    )
                    publishPeers()
                    Result.success(snapshot)
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun pauseAllOtherGroupDevices(): Int = withContext(Dispatchers.IO) {
        val myGroup = _identity.value.groupId ?: return@withContext 0
        val targets = peerMap.values.filter { it.groupId == myGroup && it.playback.isPlaying }
        var paused = 0
        for (peer in targets) {
            if (sendCommand(peer, SyncCommandAction.PAUSE).isSuccess) paused++
        }
        paused
    }

    suspend fun fetchPeerLibrary(peer: SyncPeer): Result<SyncRemoteLibrary> = withContext(Dispatchers.IO) {
        val groupId = _identity.value.groupId
            ?: return@withContext Result.failure(IllegalStateException("You must be in the same group to view library"))
        try {
            val req = Request.Builder()
                .url("http://${peer.host}:${peer.port}/sync/library?groupId=$groupId")
                .get()
                .build()
            httpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("Access denied or unavailable (HTTP ${res.code})"))
                }
                val body = res.body?.string() ?: return@withContext Result.failure(IllegalStateException("Empty response"))
                val lib = libraryAdapter.fromJson(body)
                    ?: return@withContext Result.failure(IllegalStateException("Invalid library response"))
                Result.success(lib)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ---- Internal Networking ----

    private fun startHttpServer() {
        val server = try {
            ServerSocket(preferredHttpPort)
        } catch (_: Exception) {
            ServerSocket(0)
        }
        serverSocket = server
        boundHttpPort = server.localPort

        httpThread = thread(name = "QuasarSyncHttp-$boundHttpPort", isDaemon = true) {
            while (_isRunning.value && !server.isClosed) {
                try {
                    val client = server.accept()
                    scope?.launch(Dispatchers.IO) {
                        handleHttpClient(client)
                    }
                } catch (_: Exception) {
                    if (!_isRunning.value) break
                }
            }
        }
    }

    private fun handleHttpClient(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 5000
                val input = BufferedInputStream(s.getInputStream())
                val headerBuf = ByteArrayOutputStream()
                var prev3 = 0
                var prev2 = 0
                var prev1 = 0
                while (true) {
                    val b = input.read()
                    if (b == -1) return
                    headerBuf.write(b)
                    if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                        break
                    }
                    prev3 = prev2; prev2 = prev1; prev1 = b
                    if (headerBuf.size() > 32_768) return
                }

                val headerText = headerBuf.toString(StandardCharsets.UTF_8.name())
                val lines = headerText.split("\r\n")
                val reqLine = lines.firstOrNull()?.split(" ") ?: return
                if (reqLine.size < 2) return
                val method = reqLine[0].uppercase()
                val rawTarget = reqLine[1]
                val path = rawTarget.substringBefore('?')
                val queryStr = rawTarget.substringAfter('?', "")
                val queryParams = parseQuery(queryStr)

                var contentLength = 0
                for (i in 1 until lines.size) {
                    val line = lines[i]
                    val idx = line.indexOf(':')
                    if (idx > 0 && line.substring(0, idx).trim().equals("Content-Length", ignoreCase = true)) {
                        contentLength = line.substring(idx + 1).trim().toIntOrNull() ?: 0
                    }
                }

                val bodyBytes = if (contentLength > 0 && contentLength <= 2_000_000) {
                    val buf = ByteArray(contentLength)
                    var readTotal = 0
                    while (readTotal < contentLength) {
                        val r = input.read(buf, readTotal, contentLength - readTotal)
                        if (r <= 0) break
                        readTotal += r
                    }
                    buf
                } else ByteArray(0)
                val bodyStr = String(bodyBytes, StandardCharsets.UTF_8)
                val remoteIp = s.inetAddress.hostAddress ?: "127.0.0.1"

                val (statusCode, responseJson) = routeRequest(method, path, queryParams, bodyStr, remoteIp)
                writeHttpResponse(s, statusCode, responseJson)
            } catch (_: Exception) {}
        }
    }

    private fun routeRequest(
        method: String,
        path: String,
        query: Map<String, String>,
        body: String,
        remoteIp: String
    ): Pair<Int, String> {
        val cur = _identity.value
        return when {
            method == "GET" && path == "/sync/ping" -> {
                val selfPeer = SyncPeer(
                    deviceId = cur.deviceId,
                    deviceName = cur.deviceName,
                    platform = cur.platform,
                    host = _localIp.value,
                    port = boundHttpPort,
                    groupId = cur.groupId,
                    groupName = cur.groupName,
                    playback = bridge.getPlaybackSnapshot(),
                    lastSeenMs = System.currentTimeMillis()
                )
                200 to peerAdapter.toJson(selfPeer)
            }

            method == "POST" && path == "/sync/invite" -> {
                val req = try { inviteAdapter.fromJson(body) } catch (_: Exception) { null }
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
                    receivedAtMs = System.currentTimeMillis()
                )
                _incomingInvites.update { list ->
                    (list.filterNot { it.groupId == invite.groupId && it.fromDeviceId == invite.fromDeviceId } + invite)
                }
                // Also register inviter as a known peer immediately
                scope?.launch(Dispatchers.IO) { pingAndRegisterPeer(resolvedHost, req.fromPort) }
                200 to """{"ok":true}"""
            }

            method == "POST" && path == "/sync/invite-response" -> {
                val resp = try { inviteRespAdapter.fromJson(body) } catch (_: Exception) { null }
                    ?: return 400 to """{"error":"invalid_response"}"""
                if (resp.accepted && resp.groupId == cur.groupId) {
                    val resolvedHost = if (resp.host.isBlank() || resp.host == "127.0.0.1") remoteIp else resp.host
                    scope?.launch(Dispatchers.IO) { pingAndRegisterPeer(resolvedHost, resp.port) }
                }
                200 to """{"ok":true}"""
            }

            method == "POST" && path == "/sync/command" -> {
                val cmd = try { cmdAdapter.fromJson(body) } catch (_: Exception) { null }
                    ?: return 400 to """{"error":"invalid_command"}"""
                if (cur.groupId.isNullOrBlank() || cmd.groupId != cur.groupId) {
                    return 403 to """{"error":"not_in_group"}"""
                }
                val action = try { SyncCommandAction.valueOf(cmd.action) } catch (_: Exception) { null }
                    ?: return 400 to """{"error":"unknown_action"}"""
                bridge.executeCommand(action)
                // Tiny settle delay so player state reflects the command before replying
                try { Thread.sleep(60L) } catch (_: Exception) {}
                200 to playbackAdapter.toJson(bridge.getPlaybackSnapshot())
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
                200 to libraryAdapter.toJson(payload)
            }

            else -> 404 to """{"error":"not_found"}"""
        }
    }

    private fun writeHttpResponse(socket: Socket, statusCode: Int, jsonBody: String) {
        val statusText = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            else -> "Error"
        }
        val bodyBytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $statusCode $statusText\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        val out = socket.getOutputStream()
        out.write(headers)
        out.write(bodyBytes)
        out.flush()
    }

    private fun startUdpListener() {
        val sock = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(udpPort))
                soTimeout = 1500
            }
        } catch (_: Exception) {
            null
        }
        udpListenSocket = sock ?: return

        udpThread = thread(name = "QuasarSyncUdp-$udpPort", isDaemon = true) {
            val buf = ByteArray(4096)
            while (_isRunning.value && !sock.isClosed) {
                try {
                    val packet = DatagramPacket(buf, buf.size)
                    sock.receive(packet)
                    val text = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
                    val beacon = try { beaconAdapter.fromJson(text) } catch (_: Exception) { null } ?: continue
                    if (beacon.magic != BEACON_MAGIC) continue
                    if (beacon.deviceId == _identity.value.deviceId) continue

                    val host = packet.address.hostAddress ?: continue
                    val peer = SyncPeer(
                        deviceId = beacon.deviceId,
                        deviceName = beacon.deviceName,
                        platform = beacon.platform,
                        host = host,
                        port = beacon.httpPort,
                        groupId = beacon.groupId,
                        groupName = beacon.groupName,
                        playback = beacon.playback,
                        lastSeenMs = System.currentTimeMillis()
                    )
                    peerMap[peer.deviceId] = peer
                    publishPeers()
                } catch (_: Exception) {
                    // Timeout or shutdown
                }
            }
        }
    }

    private fun sendUdpBeacon() {
        val cur = _identity.value
        val payload = UdpBeaconPayload(
            deviceId = cur.deviceId,
            deviceName = cur.deviceName,
            platform = cur.platform,
            httpPort = boundHttpPort,
            groupId = cur.groupId,
            groupName = cur.groupName,
            playback = bridge.getPlaybackSnapshot()
        )
        val data = beaconAdapter.toJson(payload).toByteArray(StandardCharsets.UTF_8)
        val targets = linkedSetOf<InetAddress>()
        try { targets.add(InetAddress.getByName("255.255.255.255")) } catch (_: Exception) {}
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (ni in interfaces) {
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) {
                    val bcast = ia.broadcast
                    if (bcast is Inet4Address) targets.add(bcast)
                }
            }
        } catch (_: Exception) {}

        try {
            DatagramSocket().use { sender ->
                sender.broadcast = true
                for (addr in targets) {
                    try {
                        sender.send(DatagramPacket(data, data.size, addr, udpPort))
                    } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
    }

    private fun refreshGroupAndManualPeers() {
        val myGroup = _identity.value.groupId
        val snapshotPeers = peerMap.values.filter {
            (!myGroup.isNullOrBlank() && it.groupId == myGroup) ||
                manualPeerKeys.contains("${it.host}:${it.port}")
        }
        for (p in snapshotPeers) {
            pingAndRegisterPeer(p.host, p.port, isManual = manualPeerKeys.contains("${p.host}:${p.port}"))
        }
    }

    private fun pingAndRegisterPeer(host: String, port: Int, isManual: Boolean = false): SyncPeer? {
        return try {
            val req = Request.Builder()
                .url("http://$host:$port/sync/ping")
                .get()
                .build()
            httpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return null
                val body = res.body?.string() ?: return null
                val parsed = peerAdapter.fromJson(body) ?: return null
                if (parsed.deviceId == _identity.value.deviceId) return null
                val normalized = parsed.copy(
                    host = host,
                    port = port,
                    lastSeenMs = System.currentTimeMillis()
                )
                if (isManual) manualPeerKeys.add("$host:$port")
                peerMap[normalized.deviceId] = normalized
                publishPeers()
                normalized
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun pruneStalePeers() {
        val now = System.currentTimeMillis()
        var removed = false
        val iter = peerMap.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (now - entry.value.lastSeenMs > PEER_TIMEOUT_MS) {
                iter.remove()
                removed = true
            }
        }
        if (removed) publishPeers()
    }

    private fun publishPeers() {
        val myGroup = _identity.value.groupId
        val sorted = peerMap.values.sortedWith(
            compareByDescending<SyncPeer> { !myGroup.isNullOrBlank() && it.groupId == myGroup }
                .thenBy { it.deviceName.lowercase() }
        )
        _peers.value = sorted
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else {
                val k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8.name())
                val v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8.name())
                k to v
            }
        }.toMap()
    }
}
