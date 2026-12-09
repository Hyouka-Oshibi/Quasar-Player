package com.hyouka.quasarplayer.sync

import com.hyouka.quasarplayer.data.PlaylistShareCodec
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import platform.Foundation.NSDate
import platform.Foundation.NSUUID
import platform.Foundation.timeIntervalSince1970
import platform.UIKit.UIDevice
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import platform.darwin.inet_ntop
import platform.posix.AF_INET
import platform.posix.IFF_LOOPBACK
import platform.posix.IFF_UP
import platform.posix.INET_ADDRSTRLEN
import platform.posix.SOCK_DGRAM
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_BROADCAST
import platform.posix.SO_REUSEADDR
import platform.posix.SO_REUSEPORT
import platform.posix.accept
import platform.posix.bind
import platform.posix.close
import platform.posix.getsockname
import platform.posix.inet_addr
import platform.posix.listen
import platform.posix.recv
import platform.posix.recvfrom
import platform.posix.send
import platform.posix.sendto
import platform.posix.setsockopt
import platform.posix.sockaddr
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import kotlin.concurrent.Volatile

private fun swapPort16(port: Int): UShort =
    (((port and 0xFF) shl 8) or ((port ushr 8) and 0xFF)).toUShort()

internal actual fun syncCurrentTimeMillis(): Long =
    (NSDate().timeIntervalSince1970 * 1000.0).toLong()

internal actual fun syncRandomId(length: Int): String =
    NSUUID().UUIDString.replace("-", "").lowercase().take(length)

internal actual fun syncIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

internal actual fun createSyncHttpClient(): HttpClient = HttpClient(Darwin) {
    engine {
        configureRequest {
            setTimeoutInterval(8.0)
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun detectPlatformLocalIpAddress(): String {
    memScoped {
        val ifap = alloc<CPointerVar<ifaddrs>>()
        if (getifaddrs(ifap.ptr) != 0) return "127.0.0.1"
        try {
            var fallback: String? = null
            var cur = ifap.value
            while (cur != null) {
                val ifa = cur.pointed
                val flags = ifa.ifa_flags.toInt()
                val isUp = (flags and IFF_UP) != 0
                val isLoopback = (flags and IFF_LOOPBACK) != 0
                val addr = ifa.ifa_addr
                if (isUp && !isLoopback && addr != null && addr.pointed.sa_family.toInt() == AF_INET) {
                    val sin = addr.reinterpret<sockaddr_in>()
                    val buf = allocArray<ByteVar>(INET_ADDRSTRLEN)
                    val ip = inet_ntop(AF_INET, sin.pointed.sin_addr.ptr, buf, INET_ADDRSTRLEN.convert())?.toKString()
                    val ifName = ifa.ifa_name?.toKString().orEmpty()
                    if (!ip.isNullOrBlank() && !ip.startsWith("169.254.") && ip != "127.0.0.1") {
                        if (ifName == "en0") return ip
                        if (fallback == null) fallback = ip
                    }
                }
                cur = ifa.ifa_next
            }
            if (fallback != null) return fallback
        } finally {
            freeifaddrs(ifap.value)
        }
    }
    return "127.0.0.1"
}

internal actual fun detectPlatformDefaultDeviceName(): String =
    UIDevice.currentDevice.name.trim().ifEmpty { "Quasar iPhone" }

internal actual fun createSyncPlatformServer(): SyncPlatformServer = IosSyncPlatformServer()

@OptIn(ExperimentalForeignApi::class)
private class IosSyncPlatformServer : SyncPlatformServer {
    @Volatile
    private var _boundHttpPort: Int = 0
    override val boundHttpPort: Int get() = _boundHttpPort

    @Volatile
    private var running = false
    private var serverScope: CoroutineScope? = null
    @Volatile
    private var httpFd: Int = -1
    @Volatile
    private var udpFd: Int = -1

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

        val fd = openTcpServer(preferredHttpPort)
        httpFd = fd
        if (fd >= 0) {
            scope.launch(Dispatchers.IO) {
                acceptLoop(fd, scope, onHttpRequest)
            }
        }

        val ufd = openUdpListener(udpPort)
        udpFd = ufd
        if (ufd >= 0) {
            scope.launch(Dispatchers.IO) {
                udpListenLoop(ufd, onUdpBeacon)
            }
        }
    }

    override fun sendUdpBroadcast(payload: String, udpPort: Int) {
        val bytes = payload.encodeToByteArray()
        if (bytes.isEmpty()) return
        val fd = socket(AF_INET, SOCK_DGRAM, 0)
        if (fd < 0) return
        try {
            memScoped {
                val yes = alloc<IntVar>().apply { value = 1 }
                setsockopt(fd, SOL_SOCKET, SO_BROADCAST, yes.ptr, sizeOf<IntVar>().convert())
                val addr = alloc<sockaddr_in>().apply {
                    sin_len = sizeOf<sockaddr_in>().convert()
                    sin_family = AF_INET.convert()
                    sin_port = swapPort16(udpPort)
                    sin_addr.s_addr = inet_addr("255.255.255.255")
                }
                bytes.usePinned { pinned ->
                    sendto(
                        fd,
                        pinned.addressOf(0),
                        bytes.size.convert(),
                        0,
                        addr.ptr.reinterpret<sockaddr>(),
                        sizeOf<sockaddr_in>().convert()
                    )
                }
            }
        } finally {
            close(fd)
        }
    }

    override fun stop() {
        if (!running) return
        running = false
        serverScope?.cancel()
        serverScope = null
        val h = httpFd; httpFd = -1
        if (h >= 0) close(h)
        val u = udpFd; udpFd = -1
        if (u >= 0) close(u)
    }

    private fun openTcpServer(preferredPort: Int): Int {
        val fd = socket(AF_INET, SOCK_STREAM, 0)
        if (fd < 0) return -1
        memScoped {
            val yes = alloc<IntVar>().apply { value = 1 }
            setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, yes.ptr, sizeOf<IntVar>().convert())

            fun tryBind(port: Int): Boolean {
                val addr = alloc<sockaddr_in>().apply {
                    sin_len = sizeOf<sockaddr_in>().convert()
                    sin_family = AF_INET.convert()
                    sin_port = swapPort16(port)
                    sin_addr.s_addr = 0u
                }
                return bind(fd, addr.ptr.reinterpret<sockaddr>(), sizeOf<sockaddr_in>().convert()) == 0
            }

            if (!tryBind(preferredPort) && !tryBind(0)) {
                close(fd)
                return -1
            }
            if (listen(fd, 16) != 0) {
                close(fd)
                return -1
            }
            val boundAddr = alloc<sockaddr_in>()
            val len = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in>().convert() }
            if (getsockname(fd, boundAddr.ptr.reinterpret<sockaddr>(), len.ptr) == 0) {
                _boundHttpPort = swapPort16(boundAddr.sin_port.toInt()).toInt()
            } else {
                _boundHttpPort = preferredPort
            }
        }
        return fd
    }

    private fun openUdpListener(udpPort: Int): Int {
        val fd = socket(AF_INET, SOCK_DGRAM, 0)
        if (fd < 0) return -1
        memScoped {
            val yes = alloc<IntVar>().apply { value = 1 }
            setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, yes.ptr, sizeOf<IntVar>().convert())
            setsockopt(fd, SOL_SOCKET, SO_REUSEPORT, yes.ptr, sizeOf<IntVar>().convert())
            setsockopt(fd, SOL_SOCKET, SO_BROADCAST, yes.ptr, sizeOf<IntVar>().convert())
            val addr = alloc<sockaddr_in>().apply {
                sin_len = sizeOf<sockaddr_in>().convert()
                sin_family = AF_INET.convert()
                sin_port = swapPort16(udpPort)
                sin_addr.s_addr = 0u
            }
            if (bind(fd, addr.ptr.reinterpret<sockaddr>(), sizeOf<sockaddr_in>().convert()) != 0) {
                close(fd)
                return -1
            }
        }
        return fd
    }

    private fun acceptLoop(
        serverFd: Int,
        scope: CoroutineScope,
        onHttpRequest: suspend (String, String, Map<String, String>, String, String) -> Pair<Int, String>
    ) {
        while (running) {
            val (clientFd, remoteIp) = memScoped {
                val clientAddr = alloc<sockaddr_in>()
                val len = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in>().convert() }
                val cfd = accept(serverFd, clientAddr.ptr.reinterpret<sockaddr>(), len.ptr)
                if (cfd < 0) return@memScoped -1 to "127.0.0.1"
                val buf = allocArray<ByteVar>(INET_ADDRSTRLEN)
                val ip = inet_ntop(AF_INET, clientAddr.sin_addr.ptr, buf, INET_ADDRSTRLEN.convert())?.toKString()
                    ?: "127.0.0.1"
                cfd to ip
            }
            if (clientFd < 0) {
                if (!running) break
                continue
            }
            scope.launch(Dispatchers.IO) {
                handleClient(clientFd, remoteIp, onHttpRequest)
            }
        }
    }

    private suspend fun handleClient(
        clientFd: Int,
        remoteIp: String,
        onHttpRequest: suspend (String, String, Map<String, String>, String, String) -> Pair<Int, String>
    ) {
        try {
            val raw = readHttpMessage(clientFd) ?: return
            val sep = raw.indexOf("\r\n\r\n")
            if (sep < 0) return
            val headerText = raw.substring(0, sep)
            val bodyStr = raw.substring(sep + 4)

            val lines = headerText.split("\r\n")
            val reqLine = lines.firstOrNull()?.split(" ") ?: return
            if (reqLine.size < 2) return
            val method = reqLine[0].uppercase()
            val rawTarget = reqLine[1]
            val path = rawTarget.substringBefore('?')
            val queryStr = rawTarget.substringAfter('?', "")
            val queryParams = parseQuery(queryStr)

            val (statusCode, responseJson) = onHttpRequest(method, path, queryParams, bodyStr, remoteIp)
            val statusText = when (statusCode) {
                200 -> "OK"
                400 -> "Bad Request"
                403 -> "Forbidden"
                404 -> "Not Found"
                else -> "Error"
            }
            val bodyBytes = responseJson.encodeToByteArray()
            val headers = buildString {
                append("HTTP/1.1 $statusCode $statusText\r\n")
                append("Content-Type: application/json; charset=utf-8\r\n")
                append("Content-Length: ${bodyBytes.size}\r\n")
                append("Connection: close\r\n\r\n")
            }.encodeToByteArray()
            val full = ByteArray(headers.size + bodyBytes.size)
            headers.copyInto(full, 0)
            bodyBytes.copyInto(full, headers.size)
            full.usePinned { pinned ->
                var sent = 0
                while (sent < full.size) {
                    val n = send(clientFd, pinned.addressOf(sent), (full.size - sent).convert(), 0).toInt()
                    if (n <= 0) break
                    sent += n
                }
            }
        } catch (_: Exception) {
        } finally {
            close(clientFd)
        }
    }

    private fun readHttpMessage(clientFd: Int): String? {
        val chunk = ByteArray(4096)
        val collected = mutableListOf<Byte>()
        var headerEnd = -1
        var contentLength = 0

        chunk.usePinned { pinned ->
            while (collected.size < 2_000_000) {
                val n = recv(clientFd, pinned.addressOf(0), chunk.size.convert(), 0).toInt()
                if (n <= 0) break
                for (i in 0 until n) collected.add(chunk[i])
                if (headerEnd == -1 && collected.size >= 4) {
                    val str = collected.toByteArray().decodeToString()
                    val idx = str.indexOf("\r\n\r\n")
                    if (idx >= 0) {
                        headerEnd = idx + 4
                        val lines = str.substring(0, idx).split("\r\n")
                        for (line in lines) {
                            val colon = line.indexOf(':')
                            if (colon > 0 && line.substring(0, colon).trim().equals("Content-Length", ignoreCase = true)) {
                                contentLength = line.substring(colon + 1).trim().toIntOrNull() ?: 0
                            }
                        }
                    }
                }
                if (headerEnd >= 0 && collected.size >= headerEnd + contentLength) break
            }
        }
        return if (collected.isEmpty()) null else collected.toByteArray().decodeToString()
    }

    private fun udpListenLoop(
        sockFd: Int,
        onUdpBeacon: (payload: String, senderHost: String) -> Unit
    ) {
        val buf = ByteArray(4096)
        buf.usePinned { pinned ->
            while (running) {
                memScoped {
                    val senderAddr = alloc<sockaddr_in>()
                    val len = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in>().convert() }
                    val n = recvfrom(
                        sockFd,
                        pinned.addressOf(0),
                        buf.size.convert(),
                        0,
                        senderAddr.ptr.reinterpret<sockaddr>(),
                        len.ptr
                    ).toInt()
                    if (n <= 0) {
                        if (!running) return
                        return@memScoped
                    }
                    val ipBuf = allocArray<ByteVar>(INET_ADDRSTRLEN)
                    val host = inet_ntop(AF_INET, senderAddr.sin_addr.ptr, ipBuf, INET_ADDRSTRLEN.convert())?.toKString()
                        ?: return@memScoped
                    val text = buf.decodeToString(0, n)
                    onUdpBeacon(text, host)
                }
            }
        }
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
