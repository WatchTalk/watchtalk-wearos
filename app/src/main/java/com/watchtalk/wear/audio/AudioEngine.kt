package com.watchtalk.wear.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.watchtalk.wear.protocol.WavParser
import com.watchtalk.wear.protocol.WireAudioFormat
import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

interface AudioEngining {
    var onUplinkFrame: ((ByteArray) -> Unit)?
    var onFailure: (() -> Unit)?
    val isRunning: Boolean
    var isMuted: Boolean

    fun start(): Boolean
    fun stop()
    fun enqueueDownlinkPcm(pcm24kMono: ByteArray)
    fun enqueueWavClip(wavBytes: ByteArray): Boolean
    fun clearPlayback()
    fun beginAgentTurn() {}
    fun endAgentTurn() {}
}

/**
 * Full-duplex voice communication audio engine on Wear OS (SPEC §5):
 * - 16 kHz mono PCM16LE uplink via `VOICE_COMMUNICATION` + hardware AEC/NS/AGC + speaker-echo guard
 * - 24 kHz mono PCM16LE downlink via `USAGE_VOICE_COMMUNICATION` with turn preroll jitter buffer
 *   and instant `flush()` on `playback.clear`
 */
class AndroidCallAudioEngine(
    context: Context,
) : AudioEngining {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)

    @Volatile
    override var onUplinkFrame: ((ByteArray) -> Unit)? = null

    @Volatile
    override var onFailure: (() -> Unit)? = null

    private val running = AtomicBoolean(false)
    override val isRunning: Boolean get() = running.get()

    @Volatile
    override var isMuted: Boolean = false

    private val playbackQueue = ArrayBlockingQueue<ByteArray>(512)
    private val uplinkQueue = ArrayBlockingQueue<ByteArray>(16)
    private val turnActive = AtomicBoolean(false)
    private val prerollRequested = AtomicBoolean(true)
    @Volatile private var echoGuardUntilElapsedMs: Long = 0L
    @Volatile private var onBuiltinSpeaker: Boolean = true
    @Volatile private var hasHardwareAec: Boolean = false
    @Volatile private var appliedCommunicationDevice: Boolean = false
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var focusRequest: AudioFocusRequest? = null
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL
    private var captureThread: Thread? = null
    private var uplinkThread: Thread? = null
    private var playbackThread: Thread? = null
    private val clearGeneration = AtomicInteger(0)

    @SuppressLint("MissingPermission")
    override fun start(): Boolean {
        if (running.get()) return true
        try {
            requestVoiceAudioFocus()
            val preferredDevice = configureCommunicationRouting()

            val uplinkRate = WireAudioFormat.UPLINK.sampleRate
            val frameBytes = WireAudioFormat.UPLINK.byteCount(WireAudioFormat.DEFAULT_FRAME_MILLISECONDS) // 640 bytes (20 ms)
            val minRecordBuf = AudioRecord.getMinBufferSize(
                uplinkRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minRecordBuf <= 0) {
                stop()
                return false
            }

            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                uplinkRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minRecordBuf * 2, frameBytes * 8),
            )
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                stop()
                return false
            }

            attachVoiceEffects(record.audioSessionId)
            hasHardwareAec = aec?.enabled == true

            val downlinkRate = WireAudioFormat.DOWNLINK.sampleRate
            val minTrackBuf = AudioTrack.getMinBufferSize(
                downlinkRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minTrackBuf <= 0) {
                record.release()
                stop()
                return false
            }

            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(downlinkRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()
            val targetTrackBuf = maxOf(minTrackBuf * 4, WireAudioFormat.DOWNLINK.byteCount(320))

            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(targetTrackBuf)
                .build()

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                Log.w(TAG, "AudioTrack failed to initialize (state=${track.state})")
                track.release()
                record.release()
                stop()
                return false
            }

            val routedType = track.routedDevice?.type ?: preferredDevice?.type
            onBuiltinSpeaker = !isHeadsetDeviceType(routedType)
            turnActive.set(false)
            prerollRequested.set(true)
            echoGuardUntilElapsedMs = 0L
            loggedFirstWrite = false
            loggedTurnWrite = false

            Log.i(
                TAG,
                "AudioEngine started: downlink=${downlinkRate}Hz buf=$targetTrackBuf sessionId=${record.audioSessionId} " +
                    "aec=${aec?.enabled} ns=${ns?.enabled} " +
                    "mode=${audioManager?.mode} preferred=${preferredDevice?.type} routed=${track.routedDevice?.type} speaker=$onBuiltinSpeaker"
            )

            playbackQueue.clear()
            uplinkQueue.clear()
            audioRecord = record
            audioTrack = track
            running.set(true)

            track.play()
            record.startRecording()

            captureThread = Thread({ runCaptureLoop(record, frameBytes) }, "WatchTalk-Mic").apply {
                isDaemon = true
                start()
            }
            uplinkThread = Thread({ runUplinkLoop() }, "WatchTalk-Uplink").apply {
                isDaemon = true
                start()
            }
            playbackThread = Thread({ runPlaybackLoop(track) }, "WatchTalk-Play").apply {
                isDaemon = true
                start()
            }
            return true
        } catch (_: Exception) {
            stop()
            return false
        }
    }

    override fun beginAgentTurn() {
        turnActive.set(true)
        prerollRequested.set(true)
        loggedTurnWrite = false
        if (onBuiltinSpeaker) {
            uplinkQueue.clear()
        }
    }

    override fun endAgentTurn() {
        turnActive.set(false)
    }

    override fun enqueueDownlinkPcm(pcm24kMono: ByteArray) {
        if (!running.get() || pcm24kMono.isEmpty()) return
        if (!playbackQueue.offer(pcm24kMono)) {
            playbackQueue.poll()
            playbackQueue.offer(pcm24kMono)
        }
    }

    override fun enqueueWavClip(wavBytes: ByteArray): Boolean {
        if (!running.get()) return false
        if (wavBytes.size > 8 * 1024 * 1024) return false
        val decoded = WavParser.parse(wavBytes) ?: return false
        if (decoded.durationSeconds > 120.0) return false
        val resampled = decoded.resampleTo(WireAudioFormat.DOWNLINK.sampleRate)
        // Brief silent lead-in lets the watch speaker amp and AudioFlinger complete warmup
        // cycles before the opening consonant renders.
        playbackQueue.offer(ByteArray(WireAudioFormat.DOWNLINK.byteCount(40)))
        val chunkBytes = WireAudioFormat.DOWNLINK.byteCount(80) // 3,840 bytes (80 ms)
        var offset = 0
        while (offset < resampled.size) {
            val end = minOf(offset + chunkBytes, resampled.size)
            if (!playbackQueue.offer(resampled.copyOfRange(offset, end))) {
                break
            }
            offset = end
        }
        return true
    }

    override fun clearPlayback() {
        clearGeneration.incrementAndGet()
        turnActive.set(false)
        prerollRequested.set(true)
        echoGuardUntilElapsedMs = 0L
        playbackQueue.clear()
        val track = audioTrack ?: return
        synchronized(track) {
            try {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.play()
                }
            } catch (_: Exception) {
                // Track may already be stopping.
            }
        }
    }

    override fun stop() {
        val wasRunning = running.getAndSet(false)
        turnActive.set(false)
        prerollRequested.set(true)
        echoGuardUntilElapsedMs = 0L
        hasHardwareAec = false
        playbackQueue.clear()
        uplinkQueue.clear()

        captureThread?.interrupt()
        uplinkThread?.interrupt()
        playbackThread?.interrupt()
        captureThread = null
        uplinkThread = null
        playbackThread = null

        try {
            aec?.release()
            ns?.release()
        } catch (_: Exception) {}
        aec = null
        ns = null

        audioRecord?.let { rec ->
            try {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            } catch (_: Exception) {}
            try {
                rec.release()
            } catch (_: Exception) {}
        }
        audioRecord = null

        audioTrack?.let { trk ->
            synchronized(trk) {
                try {
                    if (trk.playState != AudioTrack.PLAYSTATE_STOPPED) {
                        trk.pause()
                        trk.flush()
                        trk.stop()
                    }
                } catch (_: Exception) {}
                try {
                    trk.release()
                } catch (_: Exception) {}
            }
        }
        audioTrack = null

        if (wasRunning) {
            restoreRoutingAndFocus()
        }
    }

    private fun runCaptureLoop(record: AudioRecord, frameBytes: Int) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val ring = Array(24) { ByteArray(frameBytes) }
        val silentFrame = ByteArray(frameBytes)
        var ringIdx = 0
        var capturedFrames = 0
        var gatedFrames = 0
        var windowMaxPeak = 0

        while (running.get() && !Thread.currentThread().isInterrupted) {
            val buffer = ring[ringIdx]
            var totalRead = 0
            while (totalRead < frameBytes && running.get()) {
                val n = record.read(buffer, totalRead, frameBytes - totalRead)
                if (n < 0) {
                    if (running.get()) {
                        onFailure?.invoke()
                    }
                    return
                }
                if (n == 0) break
                totalRead += n
            }
            if (totalRead > 0 && !isMuted && running.get()) {
                val now = SystemClock.elapsedRealtime()
                val echoWindow = onBuiltinSpeaker && (turnActive.get() || now < echoGuardUntilElapsedMs)
                var peak = 0
                var i = 0
                while (i + 1 < totalRead) {
                    val s = ((buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xFF)).toShort().toInt()
                    val a = if (s < 0) -s else s
                    if (a > peak) peak = a
                    i += 2
                }
                if (peak > windowMaxPeak) windowMaxPeak = peak

                val out: ByteArray
                if (echoWindow) {
                    // Strict half-duplex echo mute on built-in watch speaker: speaker and mic
                    // sit ~12 mm apart on the same case with no AudioFlinger AEC chain, so
                    // sending silence avoids self-interruption and phantom LLM turns.
                    gatedFrames += 1
                    out = silentFrame
                } else {
                    out = if (totalRead == frameBytes) {
                        ringIdx = (ringIdx + 1) % ring.size
                        buffer
                    } else {
                        buffer.copyOfRange(0, totalRead)
                    }
                }

                capturedFrames += 1
                if (capturedFrames % 150 == 0) {
                    Log.i(TAG, "uplink: frames=$capturedFrames maxPeak=$windowMaxPeak gated=$gatedFrames echoWin=$echoWindow")
                    windowMaxPeak = 0
                    gatedFrames = 0
                }

                if (!uplinkQueue.offer(out)) {
                    uplinkQueue.poll()
                    uplinkQueue.offer(out)
                }
            }
        }
    }

    private fun runUplinkLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        while (running.get() && !Thread.currentThread().isInterrupted) {
            val frame = try {
                uplinkQueue.poll(50, TimeUnit.MILLISECONDS) ?: continue
            } catch (_: InterruptedException) {
                return
            }
            if (!isMuted && running.get()) {
                onUplinkFrame?.invoke(frame)
            }
        }
    }

    @Volatile private var loggedFirstWrite = false
    @Volatile private var loggedTurnWrite = false

    private fun runPlaybackLoop(track: AudioTrack) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val writeScratch = ByteArray(WireAudioFormat.DOWNLINK.byteCount(80)) // 3,840 bytes (80 ms)
        val staging = ArrayDeque<ByteArray>(32)
        var stagedBytes = 0
        var headOffset = 0
        var localGen = clearGeneration.get()
        var needsPreroll = true
        var prerollStartedAtMs = 0L
        var lastWriteAtMs = 0L

        while (running.get() && !Thread.currentThread().isInterrupted) {
            val currentGen = clearGeneration.get()
            if (currentGen != localGen) {
                localGen = currentGen
                staging.clear()
                stagedBytes = 0
                headOffset = 0
                needsPreroll = true
                prerollStartedAtMs = 0L
            }

            if (prerollRequested.getAndSet(false) && stagedBytes == 0) {
                needsPreroll = true
                prerollStartedAtMs = 0L
            }

            while (true) {
                val pkt = playbackQueue.poll() ?: break
                staging.addLast(pkt)
                stagedBytes += pkt.size
            }

            if (stagedBytes == 0) {
                val first = try {
                    playbackQueue.poll(30, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    break
                }
                if (first == null) {
                    if (lastWriteAtMs > 0L && SystemClock.elapsedRealtime() - lastWriteAtMs >= IDLE_REARM_MS) {
                        needsPreroll = true
                        prerollStartedAtMs = 0L
                    }
                    continue
                }
                if (clearGeneration.get() != localGen) continue
                staging.addLast(first)
                stagedBytes += first.size
                while (true) {
                    val more = playbackQueue.poll() ?: break
                    staging.addLast(more)
                    stagedBytes += more.size
                }
            }

            if (needsPreroll) {
                val now = SystemClock.elapsedRealtime()
                if (prerollStartedAtMs == 0L) {
                    prerollStartedAtMs = now
                }
                val waitedMs = now - prerollStartedAtMs
                if (stagedBytes < PREROLL_TARGET_BYTES && turnActive.get() && waitedMs < MAX_PREROLL_WAIT_MS) {
                    val waitSlice = (MAX_PREROLL_WAIT_MS - waitedMs).coerceIn(5L, 20L)
                    val next = try {
                        playbackQueue.poll(waitSlice, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        break
                    }
                    if (next != null && clearGeneration.get() == localGen) {
                        staging.addLast(next)
                        stagedBytes += next.size
                    }
                    continue
                }
                needsPreroll = false
                prerollStartedAtMs = 0L
            }

            var chunkLen = 0
            while (chunkLen < writeScratch.size && !staging.isEmpty()) {
                val head = staging.peekFirst() ?: break
                val available = head.size - headOffset
                val toCopy = minOf(available, writeScratch.size - chunkLen)
                System.arraycopy(head, headOffset, writeScratch, chunkLen, toCopy)
                chunkLen += toCopy
                stagedBytes -= toCopy
                headOffset += toCopy
                if (headOffset >= head.size) {
                    staging.removeFirst()
                    headOffset = 0
                }
            }

            if (running.get() && track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                synchronized(track) {
                    if (running.get() && track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        runCatching { track.play() }
                    }
                }
            }

            var written = 0
            while (written < chunkLen && running.get() && clearGeneration.get() == localGen) {
                val res = track.write(writeScratch, written, chunkLen - written, AudioTrack.WRITE_BLOCKING)
                if (res > 0) {
                    val now = SystemClock.elapsedRealtime()
                    lastWriteAtMs = now
                    echoGuardUntilElapsedMs = now + ECHO_TAIL_MS
                    if (!loggedFirstWrite || !loggedTurnWrite) {
                        loggedFirstWrite = true
                        loggedTurnWrite = true
                        var peak = 0
                        var i = 0
                        while (i + 1 < chunkLen) {
                            val s = ((writeScratch[i + 1].toInt() shl 8) or (writeScratch[i].toInt() and 0xFF)).toShort().toInt()
                            val a = if (s < 0) -s else s
                            if (a > peak) peak = a
                            i += 2
                        }
                        val vol = runCatching { audioManager?.getStreamVolume(AudioManager.STREAM_VOICE_CALL) }.getOrNull()
                        track.routedDevice?.type?.let { routedType ->
                            onBuiltinSpeaker = !isHeadsetDeviceType(routedType)
                        }
                        Log.i(
                            TAG,
                            "downlink write: res=$res chunkLen=$chunkLen peak=$peak vol=$vol " +
                                "routed=${track.routedDevice?.type} speaker=$onBuiltinSpeaker playState=${track.playState}"
                        )
                    }
                    written += res
                } else if (res < 0) {
                    Log.w(TAG, "AudioTrack.write failed: $res")
                    break
                } else {
                    break
                }
            }
        }
    }

    private fun isHeadsetDeviceType(type: Int?): Boolean =
        type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET

    private fun attachVoiceEffects(sessionId: Int) {
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {}
        try {
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {}
    }

    private fun requestVoiceAudioFocus() {
        val am = audioManager ?: return
        previousAudioMode = am.mode
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener { }
            .build()
        focusRequest = req
        am.requestAudioFocus(req)
        am.mode = AudioManager.MODE_IN_COMMUNICATION
    }

    private fun configureCommunicationRouting(): AudioDeviceInfo? {
        appliedCommunicationDevice = false
        val am = audioManager ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val devices = am.availableCommunicationDevices
                val headset = devices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
                if (headset != null) {
                    appliedCommunicationDevice = am.setCommunicationDevice(headset)
                    Log.i(TAG, "setCommunicationDevice(${headset.type}:${headset.productName})=$appliedCommunicationDevice")
                    return headset
                }
                // Do not call setCommunicationDevice for TYPE_BUILTIN_SPEAKER: on Wear OS 5
                // it forces an asynchronous AudioService route teardown/replacement ~200 ms
                // after start(), stuttering the opening greeting.
                return devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            } catch (e: Exception) {
                Log.w(TAG, "setCommunicationDevice failed: ${e.message}")
            }
        }
        return null
    }

    companion object {
        private const val TAG = "WatchTalkAudio"
        private val PREROLL_TARGET_BYTES = WireAudioFormat.DOWNLINK.byteCount(180) // 8,640 bytes (180 ms)
        private const val MAX_PREROLL_WAIT_MS = 220L
        private const val IDLE_REARM_MS = 200L
        private const val ECHO_TAIL_MS = 460L
    }

    private fun restoreRoutingAndFocus() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && appliedCommunicationDevice) {
                am.clearCommunicationDevice()
            }
            appliedCommunicationDevice = false
            am.mode = previousAudioMode
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
            focusRequest = null
        } catch (_: Exception) {}
    }
}
