package com.hyouka.quasarplayer.playback

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Downmixes 2-channel 16-bit PCM stereo to dual-mono (`L' = R' = (L + R) / 2`) while [monoEnabled]
 * is true (built-in speaker output), and passes stereo through untouched when earphones or external
 * audio devices are connected.
 *
 * Keeping 2-channel output avoids AudioTrack teardown glitches on plug/unplug and keeps
 * LoudnessEnhancer on a consistent stereo channel mask.
 */
@UnstableApi
class SpeakerMonoAudioProcessor : BaseAudioProcessor() {

    @Volatile
    var monoEnabled: Boolean = false

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        return if (
            inputAudioFormat.encoding == C.ENCODING_PCM_16BIT &&
            inputAudioFormat.channelCount == 2
        ) {
            inputAudioFormat
        } else {
            AudioFormat.NOT_SET
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val outputBuffer = replaceOutputBuffer(remaining)
        if (!monoEnabled) {
            outputBuffer.put(inputBuffer)
        } else {
            while (inputBuffer.remaining() >= 4) {
                val left = inputBuffer.short.toInt()
                val right = inputBuffer.short.toInt()
                val mono = ((left + right) / 2).toShort()
                outputBuffer.putShort(mono)
                outputBuffer.putShort(mono)
            }
            if (inputBuffer.hasRemaining()) {
                outputBuffer.put(inputBuffer)
            }
        }
        outputBuffer.flip()
    }

    companion object {
        /**
         * Downmixes stereo high-resolution PCM (`FLOAT`, `24BIT`, `32BIT`) from [source] into
         * [dest] without mutating [source]'s position. Returns true if the encoding was handled.
         */
        internal fun downmixHighResStereoToMono(
            source: ByteBuffer,
            dest: ByteBuffer,
            pcmEncoding: Int
        ): Boolean {
            val start = source.position()
            val limit = source.limit()
            val remaining = limit - start
            dest.clear()
            dest.order(ByteOrder.LITTLE_ENDIAN)

            when (pcmEncoding) {
                C.ENCODING_PCM_FLOAT -> {
                    var i = start
                    while (i + 8 <= limit) {
                        val left = Float.fromBits(readIntLe(source, i))
                        val right = Float.fromBits(readIntLe(source, i + 4))
                        val monoBits = ((left + right) * 0.5f).toRawBits()
                        writeIntLe(dest, monoBits)
                        writeIntLe(dest, monoBits)
                        i += 8
                    }
                    copyTail(source, i, limit, dest)
                }
                C.ENCODING_PCM_24BIT -> {
                    var i = start
                    while (i + 6 <= limit) {
                        val left = readInt24Le(source, i)
                        val right = readInt24Le(source, i + 3)
                        val mono = (left + right) / 2
                        writeInt24Le(dest, mono)
                        writeInt24Le(dest, mono)
                        i += 6
                    }
                    copyTail(source, i, limit, dest)
                }
                C.ENCODING_PCM_24BIT_BIG_ENDIAN -> {
                    var i = start
                    while (i + 6 <= limit) {
                        val left = readInt24Be(source, i)
                        val right = readInt24Be(source, i + 3)
                        val mono = (left + right) / 2
                        writeInt24Be(dest, mono)
                        writeInt24Be(dest, mono)
                        i += 6
                    }
                    copyTail(source, i, limit, dest)
                }
                C.ENCODING_PCM_32BIT -> {
                    var i = start
                    while (i + 8 <= limit) {
                        val left = readIntLe(source, i).toLong()
                        val right = readIntLe(source, i + 4).toLong()
                        val mono = ((left + right) / 2L).toInt()
                        writeIntLe(dest, mono)
                        writeIntLe(dest, mono)
                        i += 8
                    }
                    copyTail(source, i, limit, dest)
                }
                C.ENCODING_PCM_32BIT_BIG_ENDIAN -> {
                    var i = start
                    while (i + 8 <= limit) {
                        val left = readIntBe(source, i).toLong()
                        val right = readIntBe(source, i + 4).toLong()
                        val mono = ((left + right) / 2L).toInt()
                        writeIntBe(dest, mono)
                        writeIntBe(dest, mono)
                        i += 8
                    }
                    copyTail(source, i, limit, dest)
                }
                else -> return false
            }

            dest.flip()
            return true
        }

        private fun copyTail(source: ByteBuffer, from: Int, limit: Int, dest: ByteBuffer) {
            for (i in from until limit) {
                dest.put(source.get(i))
            }
        }

        private fun readIntLe(buf: ByteBuffer, offset: Int): Int {
            return (buf.get(offset).toInt() and 0xFF) or
                ((buf.get(offset + 1).toInt() and 0xFF) shl 8) or
                ((buf.get(offset + 2).toInt() and 0xFF) shl 16) or
                (buf.get(offset + 3).toInt() shl 24)
        }

        private fun readIntBe(buf: ByteBuffer, offset: Int): Int {
            return (buf.get(offset).toInt() shl 24) or
                ((buf.get(offset + 1).toInt() and 0xFF) shl 16) or
                ((buf.get(offset + 2).toInt() and 0xFF) shl 8) or
                (buf.get(offset + 3).toInt() and 0xFF)
        }

        private fun writeIntLe(buf: ByteBuffer, value: Int) {
            buf.put((value and 0xFF).toByte())
            buf.put(((value ushr 8) and 0xFF).toByte())
            buf.put(((value ushr 16) and 0xFF).toByte())
            buf.put(((value ushr 24) and 0xFF).toByte())
        }

        private fun writeIntBe(buf: ByteBuffer, value: Int) {
            buf.put(((value ushr 24) and 0xFF).toByte())
            buf.put(((value ushr 16) and 0xFF).toByte())
            buf.put(((value ushr 8) and 0xFF).toByte())
            buf.put((value and 0xFF).toByte())
        }

        private fun readInt24Le(buf: ByteBuffer, offset: Int): Int {
            return (buf.get(offset).toInt() and 0xFF) or
                ((buf.get(offset + 1).toInt() and 0xFF) shl 8) or
                (buf.get(offset + 2).toInt() shl 16)
        }

        private fun readInt24Be(buf: ByteBuffer, offset: Int): Int {
            return (buf.get(offset).toInt() shl 16) or
                ((buf.get(offset + 1).toInt() and 0xFF) shl 8) or
                (buf.get(offset + 2).toInt() and 0xFF)
        }

        private fun writeInt24Le(buf: ByteBuffer, value: Int) {
            buf.put((value and 0xFF).toByte())
            buf.put(((value ushr 8) and 0xFF).toByte())
            buf.put(((value ushr 16) and 0xFF).toByte())
        }

        private fun writeInt24Be(buf: ByteBuffer, value: Int) {
            buf.put(((value ushr 16) and 0xFF).toByte())
            buf.put(((value ushr 8) and 0xFF).toByte())
            buf.put((value and 0xFF).toByte())
        }

        /**
         * Returns true when [deviceType] represents an external/headphone stereo-capable output
         * rather than the phone's built-in speaker or earpiece.
         */
        @SuppressLint("InlinedApi")
        fun isExternalOutputDeviceType(deviceType: Int): Boolean {
            return when (deviceType) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_LINE_ANALOG,
                AudioDeviceInfo.TYPE_LINE_DIGITAL,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_HDMI,
                AudioDeviceInfo.TYPE_HDMI_ARC,
                AudioDeviceInfo.TYPE_HDMI_EARC,
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_ACCESSORY,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_DOCK,
                AudioDeviceInfo.TYPE_DOCK_ANALOG,
                AudioDeviceInfo.TYPE_AUX_LINE,
                AudioDeviceInfo.TYPE_HEARING_AID,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_BLE_BROADCAST -> true
                else -> false
            }
        }

        /**
         * Given a set of active/connected output [AudioDeviceInfo] types, returns true when media
         * should be downmixed to mono (i.e., no external audio output is present).
         */
        fun shouldUseSpeakerMono(outputDeviceTypes: Collection<Int>): Boolean {
            return outputDeviceTypes.none { isExternalOutputDeviceType(it) }
        }
    }
}

/**
 * Media3's DefaultAudioSink bypasses custom AudioProcessors when outputting high-resolution float
 * PCM; this sink preserves speaker mono downmix on high-res stereo buffers while passing external
 * headphone/DAC audio straight through with zero copy.
 */
@UnstableApi
class SpeakerMonoAudioSink(
    delegate: AudioSink,
    private val monoEnabledProvider: () -> Boolean
) : ForwardingAudioSink(delegate) {

    private var configuredEncoding: Int = C.ENCODING_INVALID
    private var configuredChannels: Int = 0
    private var scratchBuffer: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN)
    private var activeSourceBuffer: ByteBuffer? = null
    private var activeOutputBuffer: ByteBuffer? = null

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        clearInFlightBuffer()
        if (MimeTypes.AUDIO_RAW == inputFormat.sampleMimeType) {
            configuredEncoding = inputFormat.pcmEncoding
            configuredChannels = inputFormat.channelCount
        } else {
            configuredEncoding = C.ENCODING_INVALID
            configuredChannels = 0
        }
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): Boolean {
        val inFlight = activeOutputBuffer
        if (activeSourceBuffer === buffer && inFlight != null) {
            val handled = super.handleBuffer(inFlight, presentationTimeUs, encodedAccessUnitCount)
            if (handled) {
                buffer.position(buffer.limit())
                clearInFlightBuffer()
            }
            return handled
        }

        clearInFlightBuffer()
        if (
            monoEnabledProvider() &&
            configuredChannels == 2 &&
            Util.isEncodingHighResolutionPcm(configuredEncoding) &&
            buffer.hasRemaining()
        ) {
            val remaining = buffer.remaining()
            if (scratchBuffer.capacity() < remaining) {
                scratchBuffer = ByteBuffer.allocateDirect(remaining).order(ByteOrder.LITTLE_ENDIAN)
            }
            if (SpeakerMonoAudioProcessor.downmixHighResStereoToMono(buffer, scratchBuffer, configuredEncoding)) {
                activeSourceBuffer = buffer
                activeOutputBuffer = scratchBuffer
                val handled = super.handleBuffer(scratchBuffer, presentationTimeUs, encodedAccessUnitCount)
                if (handled) {
                    buffer.position(buffer.limit())
                    clearInFlightBuffer()
                }
                return handled
            }
        }

        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
    }

    override fun handleDiscontinuity() {
        clearInFlightBuffer()
        super.handleDiscontinuity()
    }

    override fun flush() {
        clearInFlightBuffer()
        super.flush()
    }

    override fun reset() {
        clearInFlightBuffer()
        configuredEncoding = C.ENCODING_INVALID
        configuredChannels = 0
        super.reset()
    }

    override fun release() {
        clearInFlightBuffer()
        super.release()
    }

    private fun clearInFlightBuffer() {
        activeSourceBuffer = null
        activeOutputBuffer = null
    }
}
