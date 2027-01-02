/*
 * Clean-room adaptation of getdictus/dictus-android (MIT License).
 * Upstream: https://github.com/getdictus/dictus-android
 * Commit: 991a2c60f6db7fcf39c83eda9df1f6d9c170858c
 */
package io.github.daddymean.agentickeyboard.dictation

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import io.github.daddymean.agentickeyboard.util.SafeLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

interface Pcm16kRecorder {
    fun read(buffer: FloatArray, size: Int): Int
    fun stop()
    fun release()
}

/**
 * Wraps Android [AudioRecord] for 16 kHz mono Float32 capture.
 * Never prompts for permission itself; permission checks belong strictly to the Journal rationale flow.
 */
class AndroidPcm16kRecorder(private val record: AudioRecord) : Pcm16kRecorder {
    override fun read(buffer: FloatArray, size: Int): Int =
        record.read(buffer, 0, size, AudioRecord.READ_BLOCKING)

    override fun stop() {
        runCatching { record.stop() }
            .onFailure { SafeLog.w(TAG, "AudioRecord stop failed", it) }
    }

    override fun release() {
        runCatching { record.release() }
            .onFailure { SafeLog.w(TAG, "AudioRecord release failed", it) }
    }

    companion object {
        private const val TAG = "DictationAudio"

        @SuppressLint("MissingPermission")
        fun open(context: Context): Pcm16kRecorder? {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                SafeLog.w(TAG, "RECORD_AUDIO permission not granted; refusing dictation capture")
                return null
            }
            val minBytes = AudioRecord.getMinBufferSize(
                RecordingDurationPolicy.SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_FLOAT
            )
            if (minBytes <= 0) {
                SafeLog.w(TAG, "AudioRecord minimum buffer query failed")
                return null
            }
            val bufferBytes = maxOf(minBytes, DictationAudioCapture.READ_CHUNK_SAMPLES * 4 * 2)
            var created: AudioRecord? = null
            return try {
                val ar = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    RecordingDurationPolicy.SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_FLOAT,
                    bufferBytes
                )
                created = ar
                if (ar.state != AudioRecord.STATE_INITIALIZED) {
                    ar.release()
                    SafeLog.w(TAG, "AudioRecord failed to initialize")
                    return null
                }
                ar.startRecording()
                AndroidPcm16kRecorder(ar)
            } catch (e: Exception) {
                // startRecording() or construction failed: never leak the recorder.
                created?.let { ar -> runCatching { ar.release() } }
                SafeLog.w(TAG, "Failed opening AudioRecord", e)
                null
            }
        }
    }
}

/**
 * In-memory-only 16 kHz mono Float32 dictation capture.
 * Zero raw audio files are persisted to disk, and captured samples are zeroed on drain or cancel.
 */
class DictationAudioCapture(
    private val openRecorder: () -> Pcm16kRecorder?,
    private val maxSamples: Int = RecordingDurationPolicy.MAX_SAMPLE_COUNT,
    private val onEnergyUpdate: (List<Float>) -> Unit = {},
    private val onInputFailed: () -> Unit = {}
) {
    private val lock = Any()
    private val waveformEnergy = WaveformEnergy()
    private var samples = FloatArray(INITIAL_CAPACITY)
    private var sampleCount = 0

    @Volatile
    private var recorder: Pcm16kRecorder? = null

    @Volatile
    private var captureJob: Job? = null

    @Volatile
    private var stopRequested = false

    /** Incremented on every start, stop and cancel. A capture loop only writes while its own session is current. */
    private var sessionGeneration = 0

    val capturedSampleCount: Int
        get() = synchronized(lock) { sampleCount }

    fun start(scope: CoroutineScope): Boolean {
        if (captureJob?.isActive == true) return false
        val active = openRecorder() ?: run {
            onInputFailed()
            return false
        }
        synchronized(lock) {
            samples.fill(0f, 0, sampleCount)
            sampleCount = 0
        }
        waveformEnergy.reset()
        stopRequested = false
        val session = synchronized(lock) {
            sessionGeneration += 1
            sessionGeneration
        }
        recorder = active
        captureJob = scope.launch(Dispatchers.Default) {
            val chunk = FloatArray(READ_CHUNK_SAMPLES)
            var endedOnItsOwn = false
            try {
                while (isActive && !stopRequested) {
                    val read = active.read(chunk, chunk.size)
                    if (read <= 0) {
                        if (!stopRequested && isCurrentSession(session)) {
                            SafeLog.w(TAG, "Audio capture ended unexpectedly")
                            endedOnItsOwn = true
                            onInputFailed()
                        }
                        break
                    }
                    var accepted = false
                    val shouldStopAtCap = synchronized(lock) {
                        // stop/cancel may have run while read() was blocked. Never write a
                        // chunk back into a buffer that was already wiped.
                        if (stopRequested || session != sessionGeneration) {
                            return@synchronized false
                        }
                        accepted = true
                        val space = (maxSamples - sampleCount).coerceAtLeast(0)
                        val take = read.coerceAtMost(space)
                        if (take > 0) {
                            ensureCapacityLocked(sampleCount + take)
                            System.arraycopy(chunk, 0, samples, sampleCount, take)
                            sampleCount += take
                        }
                        sampleCount >= maxSamples
                    }
                    if (!accepted) break
                    waveformEnergy.push(chunk, read)
                    onEnergyUpdate(waveformEnergy.snapshot())
                    if (shouldStopAtCap) {
                        endedOnItsOwn = true
                        break
                    }
                }
            } catch (e: Exception) {
                if (!stopRequested && isCurrentSession(session)) {
                    SafeLog.w(TAG, "Audio capture loop failed", e)
                    endedOnItsOwn = true
                    onInputFailed()
                }
            } finally {
                chunk.fill(0f)
                if (endedOnItsOwn) releaseEndedRecorder(active, session)
            }
        }
        return true
    }

    private fun isCurrentSession(session: Int): Boolean = synchronized(lock) { session == sessionGeneration }

    /** The loop hit the duration cap or a read error: close the microphone instead of leaving it open. */
    private fun releaseEndedRecorder(active: Pcm16kRecorder, session: Int) {
        val owned = synchronized(lock) {
            if (session == sessionGeneration && recorder === active) {
                recorder = null
                true
            } else {
                false
            }
        }
        if (owned) {
            active.stop()
            active.release()
        }
    }

    /** Marks the session stopped and waits (bounded) for a read in flight to finish. */
    private fun endSession(): Pcm16kRecorder? {
        stopRequested = true
        synchronized(lock) { sessionGeneration += 1 }
        val active = recorder
        recorder = null
        active?.stop()
        val job = captureJob
        captureJob = null
        job?.cancel()
        if (job != null) {
            runCatching { kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(STOP_JOIN_TIMEOUT_MS) { job.join() } } }
        }
        active?.release()
        return active
    }

    fun stopAndDrain(): FloatArray {
        endSession()
        return synchronized(lock) {
            val out = FloatArray(sampleCount)
            System.arraycopy(samples, 0, out, 0, sampleCount)
            samples.fill(0f, 0, sampleCount)
            sampleCount = 0
            waveformEnergy.reset()
            out
        }
    }

    fun cancel() {
        endSession()
        synchronized(lock) {
            samples.fill(0f, 0, sampleCount)
            sampleCount = 0
            waveformEnergy.reset()
        }
    }

    private fun ensureCapacityLocked(needed: Int) {
        if (needed <= samples.size) return
        val nextSize = maxOf(needed, samples.size * 2).coerceAtMost(maxSamples)
        val grown = FloatArray(nextSize)
        System.arraycopy(samples, 0, grown, 0, sampleCount)
        samples.fill(0f, 0, sampleCount)
        samples = grown
    }

    companion object {
        private const val TAG = "DictationAudio"
        const val READ_CHUNK_SAMPLES = 1365
        private const val STOP_JOIN_TIMEOUT_MS = 1_000L
        private const val INITIAL_CAPACITY = RecordingDurationPolicy.SAMPLE_RATE_HZ * 4
    }
}
