package com.watchtalk.phone.audio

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
import com.watchtalk.phone.protocol.PhoneWavParser
import com.watchtalk.phone.protocol.PhoneWireProtocol
import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Full-duplex phone audio engine for Pixel 7a / Android phones:
 * - 16 kHz mono PCM16LE uplink via `VOICE_COMMUNICATION` with hardware AEC/NS
 * - 24 kHz mono PCM16LE downlink via `USAGE_VOICE_COMMUNICATION` with 160 ms preroll jitter buffer
 * - Live Speakerphone / Earpiece / Headset routing toggle
 */
class PhoneAudioEngine(context: Context) {
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)

    @Volatile var onUplinkFrame: ((ByteArray) -> Unit)? = null
    @Volatile var onFailure: (() -> Unit)? = null

    private val running = AtomicBoolean(false)
    val isRunning: Boolean get() = running.get()

    @Volatile var isMuted: Boolean = false

    private val _speakerphone = MutableStateFlow(true)
    val speakerphone: StateFlow<Boolean> = _speakerphone.asStateFlow()

    private val playbackQueue = ArrayBlockingQueue<ByteArray>(512)
    private val uplinkQueue = ArrayBlockingQueue<ByteArray>(16)
    private val turnActive = AtomicBoolean(false)
    private val prerollRequested = AtomicBoolean(true)
    private val clearGeneration = java.util.concurrent.atomic.AtomicInteger(0)

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var focusRequest: AudioFocusRequest? = null
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL
    private var captureThread: Thread? = null
    private var uplinkThread: Thread? = null
    private var playbackThread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running.get()) return true
        return try {
            requestVoiceAudioFocus()
            applyAudioRoute(_speakerphone.value)

            val minRecBuf = AudioRecord.getMinBufferSize(
                PhoneWireProtocol.UPLINK_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minRecBuf <= 0) {
                stop()
                return false
            }
            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                PhoneWireProtocol.UPLINK_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minRecBuf * 2, PhoneWireProtocol.UPLINK_FRAME_BYTES * 8),
            )
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                stop()
                return false
            }
            attachEffects(record.audioSessionId)

            val minTrkBuf = AudioTrack.getMinBufferSize(
                PhoneWireProtocol.DOWNLINK_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minTrkBuf <= 0) {
                record.release()
                stop()
                return false
            }
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(PhoneWireProtocol.DOWNLINK_SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()
            val trackBuf = maxOf(minTrkBuf * 4, PhoneWireProtocol.DOWNLINK_SAMPLE_RATE * 2 * 320 / 1000)
            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(trackBuf)
                .build()
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                record.release()
                stop()
                return false
            }

            Log.i(TAG, "PhoneAudioEngine started: aec=${aec?.enabled} ns=${ns?.enabled} speaker=${_speakerphone.value} buf=$trackBuf")
            playbackQueue.clear()
            uplinkQueue.clear()
            turnActive.set(false)
            prerollRequested.set(true)
            audioRecord = record
            audioTrack = track
            running.set(true)

            track.play()
            record.startRecording()

            captureThread = Thread({ runCaptureLoop(record) }, "EluvixPhone-Mic").apply {
                isDaemon = true
                start()
            }
            uplinkThread = Thread({ runUplinkLoop() }, "EluvixPhone-Uplink").apply {
                isDaemon = true
                start()
            }
            playbackThread = Thread({ runPlaybackLoop(track) }, "EluvixPhone-Play").apply {
                isDaemon = true
                start()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "PhoneAudioEngine failed to start: ${e.message}")
            stop()
            false
        }
    }

    fun setSpeakerphone(enabled: Boolean) {
        _speakerphone.value = enabled
        if (running.get()) {
            applyAudioRoute(enabled)
        }
    }

    fun beginAgentTurn() {
        turnActive.set(true)
        prerollRequested.set(true)
    }

    fun endAgentTurn() {
        turnActive.set(false)
    }

    fun enqueueDownlinkPcm(pcm24kMono: ByteArray) {
        if (!running.get() || pcm24kMono.isEmpty()) return
        if (!playbackQueue.offer(pcm24kMono)) {
            playbackQueue.poll()
            playbackQueue.offer(pcm24kMono)
        }
    }

    fun enqueueWavClip(wavBytes: ByteArray): Boolean {
        if (!running.get()) return false
        val parsed = PhoneWavParser.parse(wavBytes) ?: return false
        val resampled = parsed.resampleTo(PhoneWireProtocol.DOWNLINK_SAMPLE_RATE)
        playbackQueue.offer(ByteArray(PhoneWireProtocol.DOWNLINK_FRAME_BYTES * 2)) // 40 ms warmup
        val chunkBytes = PhoneWireProtocol.DOWNLINK_FRAME_BYTES * 4 // 80 ms
        var offset = 0
        while (offset < resampled.size) {
            val end = minOf(offset + chunkBytes, resampled.size)
            if (!playbackQueue.offer(resampled.copyOfRange(offset, end))) break
            offset = end
        }
        return true
    }

    fun clearPlayback() {
        clearGeneration.incrementAndGet()
        turnActive.set(false)
        prerollRequested.set(true)
        playbackQueue.clear()
        val track = audioTrack ?: return
        synchronized(track) {
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.play()
                }
            }
        }
    }

    fun stop() {
        val wasRunning = running.getAndSet(false)
        turnActive.set(false)
        playbackQueue.clear()
        uplinkQueue.clear()
        captureThread?.interrupt()
        uplinkThread?.interrupt()
        playbackThread?.interrupt()
        captureThread = null
        uplinkThread = null
        playbackThread = null

        runCatching { aec?.release() }
        runCatching { ns?.release() }
        aec = null
        ns = null

        audioRecord?.let { rec ->
            runCatching {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) rec.stop()
            }
            runCatching { rec.release() }
        }
        audioRecord = null

        audioTrack?.let { trk ->
            synchronized(trk) {
                runCatching {
                    if (trk.playState != AudioTrack.PLAYSTATE_STOPPED) {
                        trk.pause()
                        trk.flush()
                        trk.stop()
                    }
                }
                runCatching { trk.release() }
            }
        }
        audioTrack = null

        if (wasRunning) {
            restoreRoutingAndFocus()
        }
    }

    private fun runCaptureLoop(record: AudioRecord) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val frameBytes = PhoneWireProtocol.UPLINK_FRAME_BYTES
        val ring = Array(24) { ByteArray(frameBytes) }
        var ringIdx = 0
        while (running.get() && !Thread.currentThread().isInterrupted) {
            val buf = ring[ringIdx]
            var total = 0
            while (total < frameBytes && running.get()) {
                val n = record.read(buf, total, frameBytes - total)
                if (n < 0) {
                    if (running.get()) onFailure?.invoke()
                    return
                }
                if (n == 0) break
                total += n
            }
            if (total > 0 && !isMuted && running.get()) {
                val out = if (total == frameBytes) {
                    ringIdx = (ringIdx + 1) % ring.size
                    buf
                } else {
                    buf.copyOfRange(0, total)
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

    private fun runPlaybackLoop(track: AudioTrack) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val scratch = ByteArray(PhoneWireProtocol.DOWNLINK_FRAME_BYTES * 4) // 80 ms
        val staging = ArrayDeque<ByteArray>(32)
        var stagedBytes = 0
        var headOffset = 0
        var localGen = clearGeneration.get()
        var needsPreroll = true
        var prerollStartedAtMs = 0L
        var lastWriteAtMs = 0L

        while (running.get() && !Thread.currentThread().isInterrupted) {
            val gen = clearGeneration.get()
            if (gen != localGen) {
                localGen = gen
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
                    if (lastWriteAtMs > 0L && SystemClock.elapsedRealtime() - lastWriteAtMs >= 180L) {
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
                if (prerollStartedAtMs == 0L) prerollStartedAtMs = now
                val waited = now - prerollStartedAtMs
                if (stagedBytes < PREROLL_TARGET_BYTES && turnActive.get() && waited < MAX_PREROLL_WAIT_MS) {
                    val next = try {
                        playbackQueue.poll((MAX_PREROLL_WAIT_MS - waited).coerceIn(5L, 20L), TimeUnit.MILLISECONDS)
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
            while (chunkLen < scratch.size && !staging.isEmpty()) {
                val head = staging.peekFirst() ?: break
                val avail = head.size - headOffset
                val copy = minOf(avail, scratch.size - chunkLen)
                System.arraycopy(head, headOffset, scratch, chunkLen, copy)
                chunkLen += copy
                stagedBytes -= copy
                headOffset += copy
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
                val res = track.write(scratch, written, chunkLen - written, AudioTrack.WRITE_BLOCKING)
                if (res > 0) {
                    lastWriteAtMs = SystemClock.elapsedRealtime()
                    written += res
                } else {
                    break
                }
            }
        }
    }

    private fun attachEffects(sessionId: Int) {
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }
        }
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
        }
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
            .setOnAudioFocusChangeListener { }
            .build()
        focusRequest = req
        am.requestAudioFocus(req)
        am.mode = AudioManager.MODE_IN_COMMUNICATION
    }

    private fun applyAudioRoute(wantSpeaker: Boolean) {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                val devices = am.availableCommunicationDevices
                val headset = devices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
                val target = if (headset != null) {
                    headset
                } else if (wantSpeaker) {
                    devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                } else {
                    devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                }
                if (target != null) {
                    am.setCommunicationDevice(target)
                }
            }
        } else {
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = wantSpeaker
        }
    }

    private fun restoreRoutingAndFocus() {
        val am = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = false
            }
            am.mode = previousAudioMode
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
            focusRequest = null
        }
    }

    companion object {
        private const val TAG = "EluvixPhoneAudio"
        private const val PREROLL_TARGET_BYTES = PhoneWireProtocol.DOWNLINK_SAMPLE_RATE * 2 * 160 / 1000
        private const val MAX_PREROLL_WAIT_MS = 180L
    }
}
