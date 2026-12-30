package com.hyouka.quasarplayer.desktop

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tanh

internal enum class DesktopPcmEncoding(
    val ffmpegFormat: String,
    val ffmpegCodec: String,
    val bytesPerSample: Int,
    val bitDepth: Int
) {
    FLOAT32_LE("f32le", "pcm_f32le", 4, 32),
    INT24_LE("s24le", "pcm_s24le", 3, 24),
    INT16_LE("s16le", "pcm_s16le", 2, 16);

    fun bytesPerFrame(channels: Int): Int = bytesPerSample * channels
}

internal interface DesktopPcmSink {
    val encoding: DesktopPcmEncoding
    val sampleRate: Int
    val channels: Int
    fun start()
    fun pause()
    fun write(data: ByteArray, length: Int)
    fun drain()
    fun flushAndClose()
    fun playedFrames(): Long
}

internal object DesktopPcmDsp {
    fun applyVolumeAndGainInPlace(
        buf: ByteArray,
        length: Int,
        encoding: DesktopPcmEncoding,
        volume: Float,
        audioBalancingEnabled: Boolean,
        gainMb: Int
    ) {
        val vol = volume.toDouble()
        val balancingGain = if (audioBalancingEnabled) {
            10.0.pow(gainMb / 2000.0)
        } else {
            1.0
        }
        val combinedGain = vol * balancingGain
        if (abs(combinedGain - 1.0) < 0.0001 && !audioBalancingEnabled) return

        when (encoding) {
            DesktopPcmEncoding.FLOAT32_LE -> {
                var i = 0
                while (i + 3 < length) {
                    val bits = (buf[i].toInt() and 0xFF) or
                        ((buf[i + 1].toInt() and 0xFF) shl 8) or
                        ((buf[i + 2].toInt() and 0xFF) shl 16) or
                        (buf[i + 3].toInt() shl 24)
                    var scaled = Float.fromBits(bits).toDouble() * combinedGain
                    if (audioBalancingEnabled && abs(scaled) > 0.85) {
                        scaled = tanh(scaled)
                    }
                    val outBits = scaled.coerceIn(-1.0, 1.0).toFloat().toRawBits()
                    buf[i] = (outBits and 0xFF).toByte()
                    buf[i + 1] = ((outBits ushr 8) and 0xFF).toByte()
                    buf[i + 2] = ((outBits ushr 16) and 0xFF).toByte()
                    buf[i + 3] = ((outBits ushr 24) and 0xFF).toByte()
                    i += 4
                }
            }
            DesktopPcmEncoding.INT24_LE -> {
                var i = 0
                while (i + 2 < length) {
                    val sample = (buf[i].toInt() and 0xFF) or
                        ((buf[i + 1].toInt() and 0xFF) shl 8) or
                        (buf[i + 2].toInt() shl 16)
                    var scaled = (sample / 8388608.0) * combinedGain
                    if (audioBalancingEnabled && abs(scaled) > 0.85) {
                        scaled = tanh(scaled)
                    }
                    val clamped = (scaled * 8388608.0).roundToInt().coerceIn(-8388608, 8388607)
                    buf[i] = (clamped and 0xFF).toByte()
                    buf[i + 1] = ((clamped ushr 8) and 0xFF).toByte()
                    buf[i + 2] = ((clamped ushr 16) and 0xFF).toByte()
                    i += 3
                }
            }
            DesktopPcmEncoding.INT16_LE -> {
                var i = 0
                while (i + 1 < length) {
                    val lo = buf[i].toInt() and 0xFF
                    val hi = buf[i + 1].toInt()
                    val sample = (hi shl 8) or lo
                    var scaled = (sample / 32768.0) * combinedGain
                    if (audioBalancingEnabled && abs(scaled) > 0.85) {
                        scaled = tanh(scaled)
                    }
                    val clamped = (scaled * 32768.0).roundToInt().coerceIn(-32768, 32767)
                    buf[i] = (clamped and 0xFF).toByte()
                    buf[i + 1] = ((clamped shr 8) and 0xFF).toByte()
                    i += 2
                }
            }
        }
    }
}

internal object DesktopPcmOutputFactory {
    private val defaultSampleRates = listOf(48000, 44100)

    fun open(
        os: DesktopOs,
        preferredSampleRate: Int,
        channels: Int = 2,
        startPaused: Boolean = false
    ): DesktopPcmSink {
        val candidateRates = buildList {
            if (preferredSampleRate in 8000..192000) add(preferredSampleRate)
            for (r in defaultSampleRates) {
                if (r !in this) add(r)
            }
        }

        // OpenJDK DirectSound on Windows only supports 8/16-bit; winmm waveOut natively routes
        // 32-bit IEEE float (lossless for 24-bit FLAC) into Windows' WASAPI float audio engine.
        if (os == DesktopOs.WINDOWS) {
            for (rate in candidateRates) {
                WinMmWaveOutSink.tryOpen(rate, channels, startPaused)?.let { return it }
            }
        }

        // On Linux, libpulse-simple works on both PulseAudio and PipeWire in 32-bit float.
        if (os == DesktopOs.LINUX) {
            for (rate in candidateRates) {
                PulseSimpleSink.tryOpen(rate, channels)?.let { return it }
            }
        }

        // macOS CoreAudio JavaSound & universal fallback: probe float32 -> 24-bit -> 16-bit.
        return JavaSoundPcmSink.openBest(candidateRates, channels, startPaused)
    }
}

private class JavaSoundPcmSink(
    private val line: SourceDataLine,
    override val encoding: DesktopPcmEncoding,
    override val sampleRate: Int,
    override val channels: Int
) : DesktopPcmSink {

    override fun start() {
        try { line.start() } catch (_: Exception) {}
    }

    override fun pause() {
        try { line.stop() } catch (_: Exception) {}
    }

    override fun write(data: ByteArray, length: Int) {
        line.write(data, 0, length)
    }

    override fun drain() {
        line.drain()
    }

    override fun flushAndClose() {
        try { line.stop(); line.flush(); line.close() } catch (_: Exception) {}
    }

    override fun playedFrames(): Long = line.longFramePosition

    companion object {
        private fun toAudioFormat(encoding: DesktopPcmEncoding, sampleRate: Int, channels: Int): AudioFormat {
            val frameSize = encoding.bytesPerFrame(channels)
            val javaxEncoding = when (encoding) {
                DesktopPcmEncoding.FLOAT32_LE -> AudioFormat.Encoding.PCM_FLOAT
                DesktopPcmEncoding.INT24_LE, DesktopPcmEncoding.INT16_LE -> AudioFormat.Encoding.PCM_SIGNED
            }
            return AudioFormat(
                javaxEncoding,
                sampleRate.toFloat(),
                encoding.bitDepth,
                channels,
                frameSize,
                sampleRate.toFloat(),
                false
            )
        }

        fun openBest(
            candidateRates: List<Int>,
            channels: Int,
            startPaused: Boolean
        ): JavaSoundPcmSink {
            var lastError: Exception? = null
            val encodings = listOf(
                DesktopPcmEncoding.FLOAT32_LE,
                DesktopPcmEncoding.INT24_LE,
                DesktopPcmEncoding.INT16_LE
            )
            for (encoding in encodings) {
                for (rate in candidateRates) {
                    val format = toAudioFormat(encoding, rate, channels)
                    val info = DataLine.Info(SourceDataLine::class.java, format)
                    if (!AudioSystem.isLineSupported(info)) continue
                    try {
                        val bufferBytes = rate * encoding.bytesPerFrame(channels) / 4
                        val line = (AudioSystem.getLine(info) as SourceDataLine).apply {
                            open(format, bufferBytes)
                            if (!startPaused) start()
                        }
                        return JavaSoundPcmSink(line, encoding, rate, channels)
                    } catch (e: Exception) {
                        lastError = e
                    }
                }
            }
            throw lastError ?: IllegalStateException("No supported audio output line available")
        }
    }
}

/**
 * Windows native 32-bit IEEE float PCM sink via winmm.dll (`waveOut*`).
 * Feeds Windows' 32-bit float audio engine directly at up to 192 kHz, preserving 24-bit FLAC
 * precision without OpenJDK DirectSound's 16-bit cap.
 */
internal class WinMmWaveOutSink private constructor(
    private val winmm: WinMmLibrary,
    private val handle: Pointer,
    override val sampleRate: Int,
    override val channels: Int,
    startPaused: Boolean
) : DesktopPcmSink {

    override val encoding: DesktopPcmEncoding = DesktopPcmEncoding.FLOAT32_LE

    private val handleLock = Any()
    @Volatile
    private var closed = false
    @Volatile
    private var paused = startPaused
    private var handleClosed = false

    private class BufferSlot(initialBytes: Int) {
        val hdr = WaveHdr()
        var mem = Memory(initialBytes.toLong())
        var inFlight = false
    }

    private val bytesPerFrame = encoding.bytesPerFrame(channels)
    private val slots = Array(RING_SLOTS) {
        BufferSlot(((sampleRate / 25).coerceIn(1024, 8192)) * bytesPerFrame)
    }
    private val hdrSize = slots[0].hdr.size()
    private val mmTimeMem = Memory(12L)
    private var nextSlot = 0
    private var lastRawFrames = 0L
    private var wrappedFramesBase = 0L

    override fun start() {
        synchronized(handleLock) {
            if (!closed && paused) {
                paused = false
                winmm.waveOutRestart(handle)
            }
        }
    }

    override fun pause() {
        synchronized(handleLock) {
            if (!closed && !paused) {
                paused = true
                winmm.waveOutPause(handle)
            }
        }
    }

    override fun write(data: ByteArray, length: Int) {
        if (closed || length <= 0) return
        val slot = slots[nextSlot]
        while (!closed && slot.inFlight && !isSlotDone(slot)) {
            try {
                Thread.sleep(3L)
            } catch (_: InterruptedException) {
                return
            }
        }
        if (closed) return

        synchronized(handleLock) {
            if (closed) return
            if (slot.inFlight) {
                winmm.waveOutUnprepareHeader(handle, slot.hdr, hdrSize)
                slot.inFlight = false
            }
            if (slot.mem.size() < length.toLong()) {
                slot.mem = Memory(length.toLong())
            }
            slot.mem.write(0L, data, 0, length)
            slot.hdr.lpData = slot.mem
            slot.hdr.dwBufferLength = length
            slot.hdr.dwBytesRecorded = 0
            slot.hdr.dwUser = null
            slot.hdr.dwFlags = 0
            slot.hdr.dwLoops = 0
            slot.hdr.lpNext = null
            slot.hdr.reserved = null
            slot.hdr.write()

            val prep = winmm.waveOutPrepareHeader(handle, slot.hdr, hdrSize)
            if (prep != 0) return
            val wr = winmm.waveOutWrite(handle, slot.hdr, hdrSize)
            if (wr != 0) {
                winmm.waveOutUnprepareHeader(handle, slot.hdr, hdrSize)
                return
            }
            slot.inFlight = true
            nextSlot = (nextSlot + 1) % slots.size
        }
    }

    override fun drain() {
        while (!closed) {
            var anyActive = false
            for (slot in slots) {
                if (slot.inFlight && !isSlotDone(slot)) {
                    anyActive = true
                    break
                }
            }
            if (!anyActive) break
            try {
                Thread.sleep(5L)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    override fun flushAndClose() {
        closed = true
        synchronized(handleLock) {
            if (handleClosed) return
            handleClosed = true
            try {
                winmm.waveOutReset(handle)
            } catch (_: Exception) {}
            for (slot in slots) {
                if (slot.inFlight) {
                    try {
                        winmm.waveOutUnprepareHeader(handle, slot.hdr, hdrSize)
                    } catch (_: Exception) {}
                    slot.inFlight = false
                }
            }
            try {
                winmm.waveOutClose(handle)
            } catch (_: Exception) {}
        }
    }

    override fun playedFrames(): Long {
        synchronized(handleLock) {
            if (closed || handleClosed) return wrappedFramesBase + lastRawFrames
            mmTimeMem.setInt(0L, TIME_SAMPLES)
            mmTimeMem.setInt(4L, 0)
            mmTimeMem.setInt(8L, 0)
            val res = winmm.waveOutGetPosition(handle, mmTimeMem, 12)
            if (res != 0) return wrappedFramesBase + lastRawFrames
            val type = mmTimeMem.getInt(0L)
            val rawUint = mmTimeMem.getInt(4L).toLong() and 0xFFFF_FFFFL
            val frames = when (type) {
                TIME_SAMPLES -> rawUint
                TIME_BYTES -> rawUint / bytesPerFrame
                else -> return wrappedFramesBase + lastRawFrames
            }
            if (frames < lastRawFrames && lastRawFrames > 0x7FFF_FFFFL) {
                wrappedFramesBase += 0x1_0000_0000L
            }
            lastRawFrames = frames
            return wrappedFramesBase + frames
        }
    }

    private fun isSlotDone(slot: BufferSlot): Boolean {
        val flags = slot.hdr.readField("dwFlags") as Int
        return (flags and WHDR_DONE) != 0
    }

    @Structure.FieldOrder(
        "wFormatTag", "nChannels", "nSamplesPerSec", "nAvgBytesPerSec",
        "nBlockAlign", "wBitsPerSample", "cbSize"
    )
    class WaveFormatEx : Structure(ALIGN_NONE) {
        @JvmField var wFormatTag: Short = 0
        @JvmField var nChannels: Short = 0
        @JvmField var nSamplesPerSec: Int = 0
        @JvmField var nAvgBytesPerSec: Int = 0
        @JvmField var nBlockAlign: Short = 0
        @JvmField var wBitsPerSample: Short = 0
        @JvmField var cbSize: Short = 0
    }

    @Structure.FieldOrder(
        "lpData", "dwBufferLength", "dwBytesRecorded", "dwUser",
        "dwFlags", "dwLoops", "lpNext", "reserved"
    )
    class WaveHdr : Structure(ALIGN_NONE) {
        @JvmField var lpData: Pointer? = null
        @JvmField var dwBufferLength: Int = 0
        @JvmField var dwBytesRecorded: Int = 0
        @JvmField var dwUser: Pointer? = null
        @JvmField var dwFlags: Int = 0
        @JvmField var dwLoops: Int = 0
        @JvmField var lpNext: Pointer? = null
        @JvmField var reserved: Pointer? = null
    }

    interface WinMmLibrary : Library {
        fun waveOutOpen(
            phwo: PointerByReference,
            uDeviceID: Int,
            pwfx: WaveFormatEx,
            dwCallback: Pointer?,
            dwInstance: Pointer?,
            fdwOpen: Int
        ): Int

        fun waveOutPrepareHeader(hwo: Pointer, pwh: WaveHdr, cbwh: Int): Int
        fun waveOutUnprepareHeader(hwo: Pointer, pwh: WaveHdr, cbwh: Int): Int
        fun waveOutWrite(hwo: Pointer, pwh: WaveHdr, cbwh: Int): Int
        fun waveOutPause(hwo: Pointer): Int
        fun waveOutRestart(hwo: Pointer): Int
        fun waveOutReset(hwo: Pointer): Int
        fun waveOutClose(hwo: Pointer): Int
        fun waveOutGetPosition(hwo: Pointer, pmmt: Pointer, cbmmt: Int): Int
    }

    companion object {
        private const val WAVE_MAPPER = -1
        private const val WAVE_FORMAT_IEEE_FLOAT: Short = 3
        private const val WHDR_DONE = 0x00000001
        private const val TIME_SAMPLES = 2
        private const val TIME_BYTES = 4
        private const val RING_SLOTS = 6

        private val library: WinMmLibrary? by lazy {
            try {
                Native.load("winmm", WinMmLibrary::class.java)
            } catch (_: Throwable) {
                null
            }
        }

        fun tryOpen(sampleRate: Int, channels: Int, startPaused: Boolean): WinMmWaveOutSink? {
            val winmm = library ?: return null
            val fmt = WaveFormatEx().apply {
                wFormatTag = WAVE_FORMAT_IEEE_FLOAT
                nChannels = channels.toShort()
                nSamplesPerSec = sampleRate
                wBitsPerSample = 32
                nBlockAlign = (channels * 4).toShort()
                nAvgBytesPerSec = sampleRate * channels * 4
                cbSize = 0
                write()
            }
            val handleRef = PointerByReference()
            val res = winmm.waveOutOpen(handleRef, WAVE_MAPPER, fmt, null, null, 0)
            if (res != 0) return null
            val handle = handleRef.value ?: return null
            if (startPaused) {
                winmm.waveOutPause(handle)
            }
            return WinMmWaveOutSink(winmm, handle, sampleRate, channels, startPaused)
        }
    }
}

/**
 * Linux native 32-bit float PCM sink via libpulse-simple (supported by both PulseAudio and PipeWire).
 */
internal class PulseSimpleSink private constructor(
    private val pulse: PulseSimpleLibrary,
    private val handle: Pointer,
    override val sampleRate: Int,
    override val channels: Int
) : DesktopPcmSink {

    override val encoding: DesktopPcmEncoding = DesktopPcmEncoding.FLOAT32_LE
    private val bytesPerFrame = encoding.bytesPerFrame(channels)
    private val lock = Any()
    @Volatile
    private var closed = false
    private var freed = false
    @Volatile
    private var writtenFrames = 0L

    override fun start() {}

    override fun pause() {
        // DesktopAudioPlayer pauses feeding frames; flush buffered tail for responsive pause.
        synchronized(lock) {
            if (!closed) {
                pulse.pa_simple_flush(handle, IntByReference())
            }
        }
    }

    override fun write(data: ByteArray, length: Int) {
        if (closed || length <= 0) return
        val err = IntByReference()
        val res = synchronized(lock) {
            if (closed) return
            pulse.pa_simple_write(handle, data, NativeLong(length.toLong()), err)
        }
        if (res >= 0) {
            writtenFrames += length / bytesPerFrame
        }
    }

    override fun drain() {
        synchronized(lock) {
            if (closed) return
            pulse.pa_simple_drain(handle, IntByReference())
        }
    }

    override fun flushAndClose() {
        closed = true
        synchronized(lock) {
            if (freed) return
            freed = true
            try { pulse.pa_simple_flush(handle, IntByReference()) } catch (_: Exception) {}
            try { pulse.pa_simple_free(handle) } catch (_: Exception) {}
        }
    }

    override fun playedFrames(): Long {
        if (closed) return writtenFrames
        return try {
            val latencyUs = synchronized(lock) {
                if (closed) return writtenFrames
                pulse.pa_simple_get_latency(handle, IntByReference())
            }
            if (latencyUs < 0L) writtenFrames
            else (writtenFrames - (latencyUs * sampleRate / 1_000_000L)).coerceAtLeast(0L)
        } catch (_: Exception) {
            writtenFrames
        }
    }

    @Structure.FieldOrder("format", "rate", "channels")
    class PaSampleSpec : Structure() {
        @JvmField var format: Int = PA_SAMPLE_FLOAT32LE
        @JvmField var rate: Int = 48000
        @JvmField var channels: Byte = 2
    }

    @Structure.FieldOrder("maxlength", "tlength", "prebuf", "minreq", "fragsize")
    class PaBufferAttr : Structure() {
        @JvmField var maxlength: Int = -1
        @JvmField var tlength: Int = -1
        @JvmField var prebuf: Int = -1
        @JvmField var minreq: Int = -1
        @JvmField var fragsize: Int = -1
    }

    interface PulseSimpleLibrary : Library {
        fun pa_simple_new(
            server: String?,
            name: String,
            dir: Int,
            dev: String?,
            streamName: String,
            ss: PaSampleSpec,
            map: Pointer?,
            attr: PaBufferAttr?,
            error: IntByReference?
        ): Pointer?

        fun pa_simple_write(s: Pointer, data: ByteArray, bytes: NativeLong, error: IntByReference?): Int
        fun pa_simple_drain(s: Pointer, error: IntByReference?): Int
        fun pa_simple_flush(s: Pointer, error: IntByReference?): Int
        fun pa_simple_get_latency(s: Pointer, error: IntByReference?): Long
        fun pa_simple_free(s: Pointer)
    }

    companion object {
        private const val PA_STREAM_PLAYBACK = 1
        private const val PA_SAMPLE_FLOAT32LE = 5

        private val library: PulseSimpleLibrary? by lazy {
            try {
                Native.load("pulse-simple", PulseSimpleLibrary::class.java)
            } catch (_: Throwable) {
                null
            }
        }

        fun tryOpen(sampleRate: Int, channels: Int): PulseSimpleSink? {
            val pulse = library ?: return null
            val spec = PaSampleSpec().apply {
                format = PA_SAMPLE_FLOAT32LE
                rate = sampleRate
                this.channels = channels.toByte()
                write()
            }
            val attr = PaBufferAttr().apply {
                tlength = sampleRate * channels * 4 / 6
                write()
            }
            val err = IntByReference()
            val handle = pulse.pa_simple_new(
                null,
                "Quasar Player",
                PA_STREAM_PLAYBACK,
                null,
                "Music",
                spec,
                null,
                attr,
                err
            ) ?: return null
            return PulseSimpleSink(pulse, handle, sampleRate, channels)
        }
    }
}
