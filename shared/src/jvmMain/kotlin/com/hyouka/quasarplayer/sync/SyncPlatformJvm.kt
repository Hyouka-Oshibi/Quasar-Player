package com.hyouka.quasarplayer.sync

import com.hyouka.quasarplayer.data.PlaylistShareCodec
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal actual fun syncCurrentTimeMillis(): Long = System.currentTimeMillis()

internal actual fun syncRandomId(length: Int): String =
    UUID.randomUUID().toString().replace("-", "").take(length)

internal actual fun syncIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

internal actual fun createSyncHttpClient(): HttpClient = HttpClient(OkHttp) {
    engine {
        config {
            connectTimeout(3, TimeUnit.SECONDS)
            readTimeout(8, TimeUnit.SECONDS)
            writeTimeout(5, TimeUnit.SECONDS)
        }
    }
}

internal actual fun detectPlatformLocalIpAddress(): String {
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

internal actual fun detectPlatformDefaultDeviceName(): String {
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

internal actual fun createSyncPlatformServer(): SyncPlatformServer = JvmSyncPlatformServer()

private class JvmSyncPlatformServer : SyncPlatformServer {
    @Volatile
    private var _boundHttpPort: Int = 0
    override val boundHttpPort: Int get() = _boundHttpPort

    @Volatile
    private var running = false
    private var serverScope: CoroutineScope? = null
    private var serverSocket: ServerSocket? = null
    private var udpListenSocket: DatagramSocket? = null

    @Synchronized
    override fun start(
        preferredHttpPort: Int,
        udpPort: Int,
        onHttpRequest: suspend (
            method: String,
            path: String,
            query: Map<String, String>,
            body: String,
            remoteIp: String
        ) -> Pair<Int, String>,
        onUdpBeacon: (payload: String, senderHost: String) -> Unit
    ) {
        if (running) return
        running = true
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        serverScope = scope

        val server = try {
            ServerSocket(preferredHttpPort)
        } catch (_: Exception) {
            ServerSocket(0)
        }
        serverSocket = server
        _boundHttpPort = server.localPort

        thread(name = "QuasarSyncHttp-$boundHttpPort", isDaemon = true) {
            while (running && !server.isClosed) {
                try {
                    val client = server.accept()
                    scope.launch(Dispatchers.IO) {
                        handleHttpClient(client, onHttpRequest)
                    }
                } catch (_: Exception) {
                    if (!running) break
                }
            }
        }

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
        udpListenSocket = sock
        if (sock != null) {
            thread(name = "QuasarSyncUdp-$udpPort", isDaemon = true) {
                val buf = ByteArray(4096)
                while (running && !sock.isClosed) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        sock.receive(packet)
                        val text = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
                        val host = packet.address.hostAddress ?: continue
                        onUdpBeacon(text, host)
                    } catch (_: Exception) {
                        // Timeout or shutdown
                    }
                }
            }
        }
    }

    override fun sendUdpBroadcast(payload: String, udpPort: Int) {
        val data = payload.toByteArray(StandardCharsets.UTF_8)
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

    @Synchronized
    override fun stop() {
        if (!running) return
        running = false
        serverScope?.cancel()
        serverScope = null
        try { serverSocket?.close() } catch (_: Exception) {}
        try { udpListenSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        udpListenSocket = null
    }

    private suspend fun handleHttpClient(
        socket: Socket,
        onHttpRequest: suspend (
            method: String,
            path: String,
            query: Map<String, String>,
            body: String,
            remoteIp: String
        ) -> Pair<Int, String>
    ) {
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

                val (statusCode, responseJson) = onHttpRequest(method, path, queryParams, bodyStr, remoteIp)
                writeHttpResponse(s, statusCode, responseJson)
            } catch (_: Exception) {}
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

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else PlaylistShareCodec.percentDecode(pair.substring(0, idx)) to
                PlaylistShareCodec.percentDecode(pair.substring(idx + 1))
        }.toMap()
    }
}
