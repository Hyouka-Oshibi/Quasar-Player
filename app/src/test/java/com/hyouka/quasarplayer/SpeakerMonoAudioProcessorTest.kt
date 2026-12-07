package com.hyouka.quasarplayer

import android.media.AudioDeviceInfo
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import com.hyouka.quasarplayer.playback.SpeakerMonoAudioProcessor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
