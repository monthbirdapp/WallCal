package com.monthbird.app.speech

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Where one utterance comes from.
 *
 * The chain above never knows: a panel with a working microphone records one,
 * and a panel without one (most cheap walls, and every automated test) reads
 * a sound file dropped at a known path. The file path is a contract, not a
 * hack — it is how the full chain is verified on a bench with nobody talking,
 * and how a household with a mute panel could feed recordings from another
 * room device if that ever becomes a product need.
 *
 * Both sources produce the same thing: a finished WAV (16 kHz mono PCM) ready
 * for an [AsrProvider].
 */
interface VoiceCapture {

    /** Why this source cannot record now, or null when it can. */
    fun unavailableReason(): String?

    /**
     * Records one utterance into [out]. Returns false when the source refused
     * (no permission, no file); the caller may try another source.
     */
    suspend fun capture(out: File): Boolean
}

/** The microphone, one press = one utterance, bounded by [maxMs]. */
class MicCapture(
    private val context: Context,
    private val sampleRate: Int = 16_000,
    private val maxMs: Long = 8_000,
    /** Silence this long ends the utterance early. */
    private val stopAfterSilenceMs: Long = 1_200,
) : VoiceCapture {

    override fun unavailableReason(): String? = when {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED -> "microphone permission not granted"
        else -> null
    }

    override suspend fun capture(out: File): Boolean = withContext(Dispatchers.IO) {
        if (unavailableReason() != null) return@withContext false
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) return@withContext false
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC, sampleRate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2,
            )
        } catch (e: SecurityException) {
            return@withContext false
        }
        try {
            record.startRecording()
            val pcm = java.io.ByteArrayOutputStream()
            val buf = ShortArray(sampleRate / 10) // 100 ms
            val maxBytes = (sampleRate * 2 * maxMs / 1000).toInt()
            var silentMs = 0
            var spoke = false
            while (pcm.size() < maxBytes) {
                val n = record.read(buf, 0, buf.size)
                if (n <= 0) break
                var peak = 0
                for (i in 0 until n) peak = maxOf(peak, Math.abs(buf[i].toInt()))
                for (i in 0 until n) {
                    pcm.write(buf[i].toInt() and 0xFF)
                    pcm.write((buf[i].toInt() shr 8) and 0xFF)
                }
                if (peak > AMPLITUDE_FLOOR) {
                    spoke = true
                    silentMs = 0
                } else {
                    silentMs += 100
                    // Trailing silence ends the utterance; leading silence just waits.
                    if (spoke && silentMs >= stopAfterSilenceMs) break
                }
            }
            record.stop()
            val hadSpeech = spoke
            if (!hadSpeech) return@withContext false
            out.parentFile?.mkdirs()
            out.writeBytes(wav(pcm.toByteArray(), sampleRate))
            true
        } catch (e: Exception) {
            false
        } finally {
            runCatching { record.stop() }
            record.release()
        }
    }

    private companion object {
        /** A panel's noise floor is high; anything under this is silence. */
        const val AMPLITUDE_FLOOR = 300
    }
}

/**
 * The file source: one utterance per file, consumed on read.
 *
 * Deleting after read is the contract that makes bench testing sane — a loop
 * that pushes a file and presses the orb gets exactly one round per file, and
 * a stale file from yesterday can never answer today's question.
 */
class FileCapture(private val path: String) : VoiceCapture {

    override fun unavailableReason(): String? = null

    override suspend fun capture(out: File): Boolean = withContext(Dispatchers.IO) {
        try {
            val source = File(path)
            if (!source.isFile || source.length() == 0L) return@withContext false
            out.parentFile?.mkdirs()
            if (!source.renameTo(out)) {
                source.copyTo(out, overwrite = true)
                source.delete()
            }
            true
        } catch (e: Exception) {
            // A file the app cannot read (scoped storage, odd permissions) is
            // "no utterance this round", not a crash — the orb stays usable.
            android.util.Log.w("MonthbirdVoice", "file capture failed: $path", e)
            false
        }
    }

    companion object {
        /**
         * The known drop file NAME. It lives in the app's internal files dir:
         * an arbitrary /sdcard path is unreadable under scoped storage
         * (Android 11+), and even Android/data refuses adb on some panels —
         * the bench pushes with `run-as ... cat > files/voice_in.wav`,
         * which works everywhere and never leaves the app's own sandbox.
         */
        const val DEFAULT_NAME = "voice_in.wav"
    }
}

/** 16-bit PCM mono → RIFF/WAV bytes. */
fun wav(pcm: ByteArray, sampleRate: Int): ByteArray {
    val header = java.io.ByteArrayOutputStream(44)
    fun le32(v: Int) {
        header.write(v and 0xFF); header.write(v shr 8 and 0xFF)
        header.write(v shr 16 and 0xFF); header.write(v shr 24 and 0xFF)
    }
    fun le16(v: Int) {
        header.write(v and 0xFF); header.write(v shr 8 and 0xFF)
    }
    header.write("RIFF".toByteArray(Charsets.US_ASCII))
    le32(pcm.size + 36)
    header.write("WAVE".toByteArray(Charsets.US_ASCII))
    header.write("fmt ".toByteArray(Charsets.US_ASCII))
    le32(16)
    le16(1) // PCM
    le16(1) // mono
    le32(sampleRate)
    le32(sampleRate * 2) // byte rate
    le16(2) // block align
    le16(16) // bits
    header.write("data".toByteArray(Charsets.US_ASCII))
    le32(pcm.size)
    return header.toByteArray() + pcm
}
