package com.hyouka.quasarplayer

import android.media.AudioDeviceInfo
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import com.hyouka.quasarplayer.playback.SpeakerMonoAudioProcessor
import com.hyouka.quasarplayer.playback.SpeakerMonoAudioSink
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

@UnstableApi
class SpeakerMonoAudioProcessorTest {

    private fun pcmBuffer(vararg samples: Short): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        for (sample in samples) {
            buf.putShort(sample)
        }
        buf.flip()
        return buf
    }

    private fun readShorts(buffer: ByteBuffer): ShortArray {
        val out = ShortArray(buffer.remaining() / 2)
        for (i in out.indices) {
            out[i] = buffer.short
        }
        return out
    }

    @Test
    fun testMonoDownmix_mixesLeftAndRightEquallyWithoutOverflow() {
        val processor = SpeakerMonoAudioProcessor().apply { monoEnabled = true }
        val stereoFormat = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)

        val configured = processor.configure(stereoFormat)
        assertEquals(stereoFormat, configured)
        processor.flush()
        assertTrue(processor.isActive)

        val input = pcmBuffer(
            20_000, 0,          // Left-only -> (10000, 10000)
            0, 20_000,          // Right-only -> (10000, 10000)
            -32_768, -32_768,   // Min boundary -> (-32768, -32768)
            32_767, 32_767,     // Max boundary -> (32767, 32767)
            10_000, -10_000     // Opposite phase -> (0, 0)
        )
        processor.queueInput(input)

        val output = readShorts(processor.output)
        assertArrayEquals(
            shortArrayOf(
                10_000, 10_000,
                10_000, 10_000,
                -32_768, -32_768,
                32_767, 32_767,
                0, 0
            ),
            output
        )
    }

    @Test
    fun testStereoPassthrough_preservesDistinctChannelsWhenDisabled() {
        val processor = SpeakerMonoAudioProcessor().apply { monoEnabled = false }
        val stereoFormat = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)

        processor.configure(stereoFormat)
        processor.flush()

        val input = pcmBuffer(20_000, -10_000, -5_000, 15_000)
        processor.queueInput(input)

        assertArrayEquals(shortArrayOf(20_000, -10_000, -5_000, 15_000), readShorts(processor.output))
    }

    @Test
    fun testDynamicToggle_switchesLiveWithoutReconfigure() {
        val processor = SpeakerMonoAudioProcessor().apply { monoEnabled = true }
        processor.configure(AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))
        processor.flush()

        processor.queueInput(pcmBuffer(12_000, 0))
        assertArrayEquals(shortArrayOf(6_000, 6_000), readShorts(processor.output))

        // Simulate plugging in earphones mid-stream
        processor.monoEnabled = false
        processor.queueInput(pcmBuffer(12_000, 0))
        assertArrayEquals(shortArrayOf(12_000, 0), readShorts(processor.output))

        // Simulate unplugging earphones mid-stream
        processor.monoEnabled = true
        processor.queueInput(pcmBuffer(0, -8_000))
        assertArrayEquals(shortArrayOf(-4_000, -4_000), readShorts(processor.output))
    }

    @Test
    fun testUnsupportedFormats_bypassCleanly() {
        val processor = SpeakerMonoAudioProcessor().apply { monoEnabled = true }

        val monoResult = processor.configure(AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT))
        assertEquals(AudioFormat.NOT_SET, monoResult)
        processor.flush()
        assertFalse(processor.isActive)

        val floatResult = processor.configure(AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        assertEquals(AudioFormat.NOT_SET, floatResult)
        processor.flush()
        assertFalse(processor.isActive)
    }

    @Test
    fun testShouldUseSpeakerMono_classifiesBuiltInVsExternalDevices() {
        assertTrue(
            SpeakerMonoAudioProcessor.shouldUseSpeakerMono(
                listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
            )
        )
        assertFalse(
            SpeakerMonoAudioProcessor.shouldUseSpeakerMono(
                listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
            )
        )
        assertFalse(
            SpeakerMonoAudioProcessor.shouldUseSpeakerMono(
                listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_WIRED_HEADSET)
            )
        )
        assertFalse(
            SpeakerMonoAudioProcessor.shouldUseSpeakerMono(
                listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_USB_HEADSET)
            )
        )
        assertFalse(
            SpeakerMonoAudioProcessor.shouldUseSpeakerMono(
                listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_USB_DEVICE)
            )
        )
        assertFalse(
            SpeakerMonoAudioProcessor.shouldUseSpeakerMono(
                listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            )
        )
        assertFalse(
            SpeakerMonoAudioProcessor.shouldUseSpeakerMono(
                listOf(AudioDeviceInfo.TYPE_BLE_HEADSET)
            )
        )
    }

    @Test
    fun testHighResFloatSink_passthroughWhenMonoDisabled_andDownmixWithStableRetryBufferWhenEnabled() {
        var mono = false
        var acceptNext = true
        val receivedBuffers = mutableListOf<ByteBuffer>()
        val capturedFloats = mutableListOf<Float>()

        val fakeSink = object : AudioSink {
            override fun setListener(listener: AudioSink.Listener) {}
            override fun supportsFormat(format: Format): Boolean = true
            override fun getFormatSupport(format: Format): Int = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            override fun getCurrentPositionUs(sourceEnded: Boolean): Long = 0L
            override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {}
            override fun play() {}
            override fun handleDiscontinuity() {}
            override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
                receivedBuffers.add(buffer)
                if (!acceptNext) return false
                while (buffer.remaining() >= 4) {
                    capturedFloats.add(buffer.float)
                }
                return true
            }
            override fun playToEndOfStream() {}
            override fun isEnded(): Boolean = false
            override fun hasPendingData(): Boolean = false
            override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {}
            override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
            override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {}
            override fun getSkipSilenceEnabled(): Boolean = false
            override fun setAudioAttributes(audioAttributes: AudioAttributes) {}
            override fun getAudioAttributes(): AudioAttributes? = null
            override fun setAudioSessionId(audioSessionId: Int) {}
            override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {}
            override fun enableTunnelingV21() {}
            override fun disableTunneling() {}
            override fun setVolume(volume: Float) {}
            override fun pause() {}
            override fun flush() {}
            override fun reset() {}
        }

        val sink = SpeakerMonoAudioSink(fakeSink) { mono }
        val floatStereo = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .setChannelCount(2)
            .setSampleRate(96_000)
            .build()
        sink.configure(floatStereo, 0, null)

        // External DAC/headphones: exact same buffer reference, full float precision preserved
        val tiny24BitVal = 1.0f / 8_388_608.0f
        val passthroughBuf = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(tiny24BitVal)
            putFloat(-0.5f)
            flip()
        }
        assertTrue(sink.handleBuffer(passthroughBuf, 0L, 1))
        assertSame(passthroughBuf, receivedBuffers.last())
        assertEquals(listOf(tiny24BitVal, -0.5f), capturedFloats)

        // Built-in speaker with backpressure retry: must pass identical scratch buffer reference on retry
        mono = true
        capturedFloats.clear()
        receivedBuffers.clear()
        val speakerBuf = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(0.8f)
            putFloat(-0.2f)
            flip()
        }
        acceptNext = false
        assertFalse(sink.handleBuffer(speakerBuf, 1000L, 1))
        assertEquals(0, speakerBuf.position())

        acceptNext = true
        assertTrue(sink.handleBuffer(speakerBuf, 1000L, 1))
        assertEquals(2, receivedBuffers.size)
        assertSame(receivedBuffers[0], receivedBuffers[1])
        assertEquals(speakerBuf.limit(), speakerBuf.position())
        assertEquals(0.3f, capturedFloats[0], 1e-6f)
        assertEquals(0.3f, capturedFloats[1], 1e-6f)
    }

    @Test
    fun testHighRes24BitAnd32BitDownmix_preservesFullPrecisionWithoutOverflow() {
        // 24-bit LE stereo: L = +5, R = +1 -> mono = +3 (sub-16-bit precision preserved)
        val src24 = ByteBuffer.allocateDirect(6).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(5); put(0); put(0)
            put(1); put(0); put(0)
            flip()
        }
        val dst24 = ByteBuffer.allocateDirect(6).order(ByteOrder.LITTLE_ENDIAN)
        assertTrue(SpeakerMonoAudioProcessor.downmixHighResStereoToMono(src24, dst24, C.ENCODING_PCM_24BIT))
        val l24 = (dst24.get(0).toInt() and 0xFF) or ((dst24.get(1).toInt() and 0xFF) shl 8) or (dst24.get(2).toInt() shl 16)
        val r24 = (dst24.get(3).toInt() and 0xFF) or ((dst24.get(4).toInt() and 0xFF) shl 8) or (dst24.get(5).toInt() shl 16)
        assertEquals(3, l24)
        assertEquals(3, r24)

        // 32-bit LE stereo at Int.MAX_VALUE / Int.MIN_VALUE must not overflow
        val src32 = ByteBuffer.allocateDirect(16).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(Int.MAX_VALUE); putInt(Int.MAX_VALUE)
            putInt(Int.MIN_VALUE); putInt(Int.MIN_VALUE)
            flip()
        }
        val dst32 = ByteBuffer.allocateDirect(16).order(ByteOrder.LITTLE_ENDIAN)
        assertTrue(SpeakerMonoAudioProcessor.downmixHighResStereoToMono(src32, dst32, C.ENCODING_PCM_32BIT))
        assertEquals(Int.MAX_VALUE, dst32.int)
        assertEquals(Int.MAX_VALUE, dst32.int)
        assertEquals(Int.MIN_VALUE, dst32.int)
        assertEquals(Int.MIN_VALUE, dst32.int)
    }
}
