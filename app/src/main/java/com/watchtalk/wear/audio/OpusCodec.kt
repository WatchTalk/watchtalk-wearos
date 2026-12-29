package com.watchtalk.wear.audio

import com.watchtalk.wear.protocol.WireAudioFormat
import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusDecoder
import io.github.jaredmdobson.concentus.OpusEncoder
import io.github.jaredmdobson.concentus.OpusMode
import io.github.jaredmdobson.concentus.OpusSignal
import java.util.Collections

/**
 * Native C `libopus` JNI bindings (`libwatchtalk_opus.so`, ARM NEON `-O3`).
 * Falls back transparently to pure-Java Concentus when running on host JVM unit tests
 * where the Android `.so` is not present.
 */
internal object NativeOpus {
    val isAvailable: Boolean = run {
        val loaded = try {
            System.loadLibrary("watchtalk_opus")
            true
        } catch (_: Throwable) {
            false
        }
        runCatching {
            android.util.Log.i("WatchTalkAudio", "NativeOpus loaded=$loaded")
        }
        loaded
    }

    @JvmStatic external fun encoderCreate(sampleRate: Int, bitRate: Int): Long
    @JvmStatic external fun encoderEncode(
        handle: Long,
        pcmS16Le: ByteArray,
        pcmOffset: Int,
        frameSamples: Int,
        outPacket: ByteArray,
    ): Int
    @JvmStatic external fun encoderReset(handle: Long)
    @JvmStatic external fun encoderDestroy(handle: Long)

    @JvmStatic external fun decoderCreate(sampleRate: Int): Long
    @JvmStatic external fun decoderDecode(
        handle: Long,
        packet: ByteArray,
        packetLen: Int,
        outPcmS16Le: ByteArray,
        maxFrameSamples: Int,
    ): Int
    @JvmStatic external fun decoderReset(handle: Long)
    @JvmStatic external fun decoderDestroy(handle: Long)
}

/**
 * 20 ms RFC 6716 Opus uplink encoder (16 kHz mono, 24 kbps) and
 * downlink decoder (24 kHz mono), matching SPEC §5.6 and `server/watchtalk_server/codec.py`.
 */
class WireOpusEncoder(
    val sampleRate: Int = WireAudioFormat.UPLINK.sampleRate,
    bitRate: Int = 24_000,
) {
    private val frameSamples = sampleRate * FRAME_DURATION_MS / 1000
    private val frameBytes = frameSamples * 2
    private var nativeHandle: Long = if (NativeOpus.isAvailable) {
        NativeOpus.encoderCreate(sampleRate, bitRate)
    } else {
        0L
    }
    private val fallbackEncoder: OpusEncoder? = if (nativeHandle == 0L) {
        OpusEncoder(sampleRate, 1, OpusApplication.OPUS_APPLICATION_VOIP).apply {
            bitrate = bitRate
            complexity = 1
            signalType = OpusSignal.OPUS_SIGNAL_VOICE
            forceMode = OpusMode.MODE_SILK_ONLY
            enableAnalysis = false
        }
    } else {
        null
    }
    private val pcmShorts: ShortArray? = if (nativeHandle == 0L) ShortArray(frameSamples) else null
    private val packetBuffer = ByteArray(MAX_PACKET_BYTES)
    private val pendingBuffer = ByteArray(frameBytes)
    private var pendingLen = 0

    private fun encodeSingleFrame(src: ByteArray, offset: Int): ByteArray? {
        val handle = nativeHandle
        if (handle != 0L) {
            val encodedLen = NativeOpus.encoderEncode(handle, src, offset, frameSamples, packetBuffer)
            return if (encodedLen > 0) packetBuffer.copyOfRange(0, encodedLen) else null
        }

        val enc = fallbackEncoder ?: return null
        val shorts = pcmShorts ?: return null
        var b = offset
        for (i in 0 until frameSamples) {
            val lo = src[b].toInt() and 0xFF
            val hi = src[b + 1].toInt() shl 8
            shorts[i] = (hi or lo).toShort()
            b += 2
        }
        val encodedLen = enc.encode(shorts, 0, frameSamples, packetBuffer, 0, packetBuffer.size)
        return if (encodedLen > 0) packetBuffer.copyOfRange(0, encodedLen) else null
    }

    /**
     * Buffers incoming PCM16LE mono samples and emits one raw Opus packet per 20 ms frame.
     */
    @Synchronized
    fun encode(pcmS16Le: ByteArray): List<ByteArray> {
        if (pcmS16Le.isEmpty()) return emptyList()
        if (pendingLen == 0 && pcmS16Le.size == frameBytes) {
            val pkt = encodeSingleFrame(pcmS16Le, 0)
            return if (pkt != null) Collections.singletonList(pkt) else emptyList()
        }

        val out = ArrayList<ByteArray>((pendingLen + pcmS16Le.size) / frameBytes + 1)
        var offset = 0

        if (pendingLen > 0) {
            val need = frameBytes - pendingLen
            if (pcmS16Le.size < need) {
                System.arraycopy(pcmS16Le, 0, pendingBuffer, pendingLen, pcmS16Le.size)
                pendingLen += pcmS16Le.size
                return emptyList()
            }
            System.arraycopy(pcmS16Le, 0, pendingBuffer, pendingLen, need)
            encodeSingleFrame(pendingBuffer, 0)?.let { out.add(it) }
            pendingLen = 0
            offset = need
        }

        while (offset + frameBytes <= pcmS16Le.size) {
            encodeSingleFrame(pcmS16Le, offset)?.let { out.add(it) }
            offset += frameBytes
        }

        val rem = pcmS16Le.size - offset
        if (rem > 0) {
            System.arraycopy(pcmS16Le, offset, pendingBuffer, 0, rem)
            pendingLen = rem
        }
        return out
    }

    @Synchronized
    fun reset() {
        pendingLen = 0
        val handle = nativeHandle
        if (handle != 0L) {
            NativeOpus.encoderReset(handle)
        } else {
            try {
                fallbackEncoder?.resetState()
            } catch (_: Exception) {}
        }
    }

    @Synchronized
    fun close() {
        val handle = nativeHandle
        if (handle != 0L) {
            nativeHandle = 0L
            NativeOpus.encoderDestroy(handle)
        }
    }

    companion object {
        const val FRAME_DURATION_MS = 20
        private const val MAX_PACKET_BYTES = 1275
    }
}

class WireOpusDecoder(
    val sampleRate: Int = WireAudioFormat.DOWNLINK.sampleRate,
) {
    // Up to 120 ms per Opus packet per RFC 6716.
    private val maxFrameSamples = sampleRate * 120 / 1000
    private var nativeHandle: Long = if (NativeOpus.isAvailable) {
        NativeOpus.decoderCreate(sampleRate)
    } else {
        0L
    }
    private val decodeBytes: ByteArray? = if (nativeHandle != 0L) ByteArray(maxFrameSamples * 2) else null
    private val fallbackDecoder: OpusDecoder? = if (nativeHandle == 0L) OpusDecoder(sampleRate, 1) else null
    private val decodeShorts: ShortArray? = if (nativeHandle == 0L) ShortArray(maxFrameSamples) else null

    @Synchronized
    fun decode(packet: ByteArray): ByteArray? {
        if (packet.isEmpty()) return null
        val handle = nativeHandle
        if (handle != 0L) {
            val outBuf = decodeBytes ?: return null
            val decodedSamples = NativeOpus.decoderDecode(handle, packet, packet.size, outBuf, maxFrameSamples)
            return if (decodedSamples > 0) outBuf.copyOfRange(0, decodedSamples * 2) else null
        }

        val dec = fallbackDecoder ?: return null
        val shorts = decodeShorts ?: return null
        return try {
            val decodedSamples = dec.decode(packet, 0, packet.size, shorts, 0, maxFrameSamples, false)
            if (decodedSamples <= 0) return null
            val out = ByteArray(decodedSamples * 2)
            var b = 0
            for (i in 0 until decodedSamples) {
                val s = shorts[i].toInt()
                out[b] = (s and 0xFF).toByte()
                out[b + 1] = ((s ushr 8) and 0xFF).toByte()
                b += 2
            }
            out
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun reset() {
        val handle = nativeHandle
        if (handle != 0L) {
            NativeOpus.decoderReset(handle)
        } else {
            try {
                fallbackDecoder?.resetState()
            } catch (_: Exception) {}
        }
    }

    @Synchronized
    fun close() {
        val handle = nativeHandle
        if (handle != 0L) {
            nativeHandle = 0L
            NativeOpus.decoderDestroy(handle)
        }
    }
}
