package com.monthbird.app.speech

import android.content.Context
import android.media.MediaPlayer
import java.util.Locale

/**
 * Picks a [Speaker] and speaks through it, falling back rather than going silent.
 *
 * The wall has two ways to say something and neither is guaranteed: a device
 * engine may be missing or lack the language, and a remote service needs a key,
 * a network and a subscription. Neither is the "real" one — the setting says
 * which to try *first*, and this class makes the other the safety net. That is
 * the difference between a feature and an experiment that breaks the room's
 * silence at random.
 *
 * ```
 * preference = device  ->  DeviceSpeaker  --on failure-->  RemoteSpeaker (if configured)
 * preference = remote  ->  RemoteSpeaker  --on failure-->  DeviceSpeaker
 * ```
 *
 * Nothing here retries indefinitely: one attempt at the preferred provider, one
 * at the fallback. A briefing that needs three retries has already arrived late
 * enough that being late is the problem.
 */
class SpeechKit(
    private val context: Context,
    private val preference: Preference,
    private val remoteEndpoint: String,
    private val remoteKey: String,
    private val voiceFor: (Locale) -> String = RemoteSpeaker::defaultVoice,
) {

    enum class Preference { DEVICE, REMOTE }

    private val device = DeviceSpeaker(context)
    private var remote: RemoteSpeaker? = null
    private var player: MediaPlayer? = null

    /** Which provider would actually speak right now, or null if neither can. */
    fun activeProvider(): Preference? {
        val deviceReason = device.unavailableReason()
        val remoteSpeakers = remoteSpeaker()
        val remoteReason = remoteSpeakers?.unavailableReason()
        return when {
            preference == Preference.DEVICE -> when {
                deviceReason == null -> Preference.DEVICE
                remoteReason == null -> Preference.REMOTE
                else -> null
            }
            else -> when {
                remoteReason == null -> Preference.REMOTE
                deviceReason == null -> Preference.DEVICE
                else -> null
            }
        }
    }

    /** Why nothing can speak, for the settings page. Null when something can. */
    fun unavailableReason(): String? {
        if (activeProvider() != null) return null
        val deviceReason = device.unavailableReason() ?: "device engine unavailable"
        val remoteReason = remoteSpeaker()?.unavailableReason() ?: "remote speech not configured"
        return "device: $deviceReason; remote: $remoteReason"
    }

    /**
     * Brings up the preferred provider so the first briefing is not late.
     *
     * Called when the settings page opens or the app starts in wall mode: a
     * `TextToSpeech` engine takes about a second to initialise on the reference
     * panel, and paying that at 07:00:00 is how a briefing ends up at 07:00:03.
     */
    fun prepare(locale: Locale) {
        when (activeProvider()) {
            Preference.DEVICE -> device.prepare(locale)
            Preference.REMOTE -> Unit // nothing to warm: it is a request per call
            null -> Unit
        }
    }

    /** Speaks [text], trying the preferred provider then the other. */
    fun speak(text: String, locale: Locale) {
        if (text.isBlank()) return
        val provider = activeProvider()
        if (provider == null) {
            android.util.Log.w("MonthbirdSpeech", "no provider: ${unavailableReason()}")
            return
        }
        val ok = when (provider) {
            Preference.DEVICE -> device.speak(text, locale)
            Preference.REMOTE -> remoteSpeaker()?.speak(text, locale) == true
        }
        if (ok) return
        // The preferred provider refused at call time — a dropped network, a
        // language removed mid-run — so try the other one once.
        when (provider) {
            Preference.DEVICE -> remoteSpeaker()?.speak(text, locale)
            Preference.REMOTE -> device.speak(text, locale)
        }
    }

    /** Plays a file produced by a remote provider. Replaces anything playing. */
    fun playFile(file: java.io.File) {
        stopPlayback()
        val mp = MediaPlayer()
        runCatching {
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener { p ->
                runCatching { p.release() }
                if (player === p) player = null
            }
            mp.setOnErrorListener { p, _, _ ->
                runCatching { p.release() }
                if (player === p) player = null
                true
            }
            mp.prepare()
            mp.start()
            player = mp
        }.onFailure {
            runCatching { mp.release() }
            android.util.Log.w("MonthbirdSpeech", "briefing playback failed", it)
        }
    }

    fun stop() {
        device.stop()
        stopPlayback()
    }

    fun shutdown() {
        device.shutdown()
        remote?.shutdown()
        remote = null
        stopPlayback()
    }

    private fun stopPlayback() {
        player?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        player = null
    }

    private fun remoteSpeaker(): RemoteSpeaker? {
        if (remoteEndpoint.isBlank() || remoteKey.isBlank()) return null
        return remote ?: RemoteSpeaker(
            endpoint = remoteEndpoint,
            apiKey = remoteKey,
            voiceFor = voiceFor,
            tempDir = java.io.File(context.cacheDir, "speech"),
            onPlay = { playFile(it) },
        ).also { remote = it }
    }

    companion object {
        /**
         * Whether the device can speak at all, without a remote service.
         *
         * The settings page uses this to decide whether to offer the device
         * option; a panel with no engine and no key still gets a disabled switch
         * with the reason.
         */
        fun deviceCanSpeak(context: Context): Boolean = DeviceSpeaker.hasEngine(context)

        /** Parses the stored preference, defaulting to the device (no network, no key). */
        fun preferenceOf(raw: String): Preference =
            if (raw.trim().equals("remote", ignoreCase = true)) Preference.REMOTE
            else Preference.DEVICE
    }
}
