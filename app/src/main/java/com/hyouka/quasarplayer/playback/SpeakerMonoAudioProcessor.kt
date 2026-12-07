package com.hyouka.quasarplayer.playback

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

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
