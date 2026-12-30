package com.hyouka.quasarplayer.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DesktopPcmOutputTest {

    @Test
    fun float32DspPreserves24BitLsbPrecisionAndSoftLimitsWhenBoosted() {
        val lsb24 = 1.0f / 8_388_608.0f
        val buf = ByteArray(12)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        bb.putFloat(lsb24)
        bb.putFloat(-0.5f)
        bb.putFloat(0.9f)

        // Unity gain without audio balancing must be bit-exact passthrough
        val copy = buf.copyOf()
        DesktopPcmDsp.applyVolumeAndGainInPlace(
            buf = copy,
            length = copy.size,
            encoding = DesktopPcmEncoding.FLOAT32_LE,
            volume = 1.0f,
            audioBalancingEnabled = false,
            gainMb = 0
        )
        val readUnity = ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(lsb24, readUnity.float, 0f)
        assertEquals(-0.5f, readUnity.float, 0f)
        assertEquals(0.9f, readUnity.float, 0f)

        // Half volume keeps 24-bit precision without truncating to 16-bit
        val scaled = buf.copyOf()
        DesktopPcmDsp.applyVolumeAndGainInPlace(
            buf = scaled,
            length = scaled.size,
            encoding = DesktopPcmEncoding.FLOAT32_LE,
            volume = 0.5f,
            audioBalancingEnabled = false,
            gainMb = 0
        )
        val readScaled = ByteBuffer.wrap(scaled).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(lsb24 * 0.5f, readScaled.float, 1e-10f)
        assertEquals(-0.25f, readScaled.float, 1e-6f)
        assertEquals(0.45f, readScaled.float, 1e-6f)

        // Boosted audio balancing soft-limits hot samples inside [-1.0, 1.0]
        val boosted = buf.copyOf()
        DesktopPcmDsp.applyVolumeAndGainInPlace(
            buf = boosted,
            length = boosted.size,
            encoding = DesktopPcmEncoding.FLOAT32_LE,
            volume = 1.0f,
            audioBalancingEnabled = true,
            gainMb = 600
        )
        val readBoosted = ByteBuffer.wrap(boosted).order(ByteOrder.LITTLE_ENDIAN)
        readBoosted.float
        readBoosted.float
        val hotSample = readBoosted.float
        assertTrue("Expected soft-limited sample in (0.85, 1.0), got $hotSample", hotSample > 0.85f && hotSample < 1.0f)
    }

    @Test
    fun int24DspPreservesSub16BitResolution() {
        // 24-bit sample = +100 (below 16-bit step size of 256) and -4_000_000
        val buf = ByteArray(6)
        writeInt24Le(buf, 0, 100)
        writeInt24Le(buf, 3, -4_000_000)

        DesktopPcmDsp.applyVolumeAndGainInPlace(
            buf = buf,
            length = buf.size,
            encoding = DesktopPcmEncoding.INT24_LE,
            volume = 0.5f,
            audioBalancingEnabled = false,
            gainMb = 0
        )

        assertEquals(50, readInt24Le(buf, 0))
        assertEquals(-2_000_000, readInt24Le(buf, 3))
    }

    @Test
    fun windowsWaveOutOpens96kHzFloat32AndPlaysSilenceCleanly() {
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        if (!osName.contains("win")) return

        val sink = DesktopPcmOutputFactory.open(
            os = DesktopOs.WINDOWS,
            preferredSampleRate = 96_000,
            channels = 2,
            startPaused = false
        )
        try {
            assertEquals(DesktopPcmEncoding.FLOAT32_LE, sink.encoding)
            assertEquals(96_000, sink.sampleRate)
            val silence = ByteArray(96_000 / 25 * 8) // 40ms of 32-bit float stereo silence
            sink.write(silence, silence.size)
            sink.pause()
            sink.start()
            sink.drain()
            assertTrue(sink.playedFrames() >= 0L)
        } finally {
            sink.flushAndClose()
        }
    }

    private fun writeInt24Le(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
    }

    private fun readInt24Le(buf: ByteArray, offset: Int): Int {
        return (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            (buf[offset + 2].toInt() shl 16)
    }
}
