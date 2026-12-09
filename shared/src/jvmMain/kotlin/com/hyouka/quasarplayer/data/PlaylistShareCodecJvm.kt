package com.hyouka.quasarplayer.data

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * JVM/Android convenience wrapper reading up to 64 KB from an [InputStream] and delegating
 * to the multiplatform [PlaylistShareCodec.extractPurlFromOpusBytes] parser.
 */
fun PlaylistShareCodec.extractPurlFromOpusStream(input: InputStream, maxBytes: Int = 65536): String? {
    val raw = ByteArrayOutputStream()
    val buf = ByteArray(4096)
    var total = 0
    while (total < maxBytes) {
        val read = input.read(buf, 0, minOf(buf.size, maxBytes - total))
        if (read <= 0) break
        raw.write(buf, 0, read)
        total += read
    }
    return extractPurlFromOpusBytes(raw.toByteArray())
}
