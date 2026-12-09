package com.hyouka.quasarplayer.sync

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineDispatcher

internal expect fun syncCurrentTimeMillis(): Long

internal expect fun syncRandomId(length: Int): String

internal expect fun syncIoDispatcher(): CoroutineDispatcher

internal expect fun createSyncHttpClient(): HttpClient

internal expect fun detectPlatformLocalIpAddress(): String

internal expect fun detectPlatformDefaultDeviceName(): String

internal expect fun createSyncPlatformServer(): SyncPlatformServer

internal interface SyncPlatformServer {
    val boundHttpPort: Int

    fun start(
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
    )

    fun sendUdpBroadcast(payload: String, udpPort: Int)

    fun stop()
}
