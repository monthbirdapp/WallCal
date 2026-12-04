package com.monthbird.app.data

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.View
import android.view.HapticFeedbackConstants
import android.view.SoundEffectConstants
import com.monthbird.app.R

/**
 * The sound and the tap you feel when a wall control registers.
 *
 * Why this is a class and not two one-line calls at each tap site:
 *
 *  - **`playSoundEffect` cannot be volume-controlled.** It plays a system
 *    effect at the system's effect volume. A wall in a bedroom needs "quieter
 *    than the phone default" and the only way to get that is our own stream at
 *    our own level, so this owns a `SoundPool` with one short clip.
 *  - **Which feedback is available is a per-device fact.** A panel with no
 *    speaker, a panel with no motor, and a panel whose system touch sounds are
 *    off all look identical to a user ("no feedback") and need different
 *    handling: the first two are disabled controls, the third is a hint that
 *    something outside the app is muted. That decision is made once, here,
 *    from [Capabilities], rather than at eleven call sites.
 *  - **A silent failure must not be silent forever.** If the clip cannot be
 *    loaded this reports it instead of pretending, so the settings page can say
 *    the sound is unavailable rather than leaving a switch that does nothing.
 *
 * Deliberately not a singleton with static state: the `SoundPool` holds an
 * audio session and a decoded buffer, and a wall app that keeps one for its
 * whole lifetime is one more thing to leak. Callers hold one and release it.
 */
class TouchFeedback(private val context: Context) {

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    /** 0 while the clip is still loading; `SoundPool.play(0)` is a no-op. */
    @Volatile private var soundId = 0
    @Volatile private var pool: SoundPool? = null

    /** False when the clip could not be decoded — surfaced to the settings page. */
    @Volatile var soundAvailable = false
        private set

    /** Settings snapshot, written by the ViewModel's collector. */
    @Volatile var soundEnabled = false
    @Volatile var volumePercent = 60
    @Volatile var hapticEnabled = false

    /**
     * Loads the tap clip.
     *
     * A `SoundPool` rather than a `MediaPlayer` because this plays dozens of
     * times in a minute and must not allocate per tap: the clip is decoded once
     * into an in-memory buffer and every play reuses it.
     *
     * Stream type is MUSIC rather than SYSTEM: the system stream cannot be
     * mixed at a chosen level, and a wall is a media device that happens to be
     * playing a click.
     */
    fun prepare() {
        if (pool != null) return
        runCatching {
            val p = if (Build.VERSION.SDK_INT >= 21) {
                SoundPool.Builder()
                    .setMaxStreams(2)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .build()
            } else {
                @Suppress("DEPRECATION")
                SoundPool(2, AudioManager.STREAM_MUSIC, 0)
            }
            p.setOnLoadCompleteListener { _, _, status ->
                soundAvailable = status == 0
            }
            // One short click. Shipped as a resource rather than synthesised:
            // a tone generated in code sounds like a test beep, and this is a
            // sound a household will hear hundreds of times a day.
            soundId = p.load(context, R.raw.tap, 1)
            pool = p
        }
    }

    /** The click, if enabled and the hardware can play it. */
    fun playSound() {
        if (!soundEnabled || !soundAvailable) return
        val id = soundId
        val p = pool ?: return
        if (id == 0) return
        // Our own attenuation, because the system effect stream has a fixed
        // level. 0..100 from settings mapped to 0..1, and never true silence:
        // a wall that is "on" at 0% is a switch that appears broken.
        val left = (volumePercent.coerceIn(1, 100) / 100f)
        runCatching { p.play(id, left, left, 1, 0, 1f) }
    }

    /**
     * A short haptic tick, if enabled and the panel has a motor.
     *
     * `KEYBOARD_TAP` is the same class of feedback as a key press on a control
     * that is not a key — the alternative, `VIRTUAL_KEY`, is heavier and reads
     * as an error on a large panel.
     */
    fun vibrate() {
        if (!hapticEnabled) return
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(12)
            }
        }
    }

    /** Both at once, the state a normal tap produces. */
    fun tick() {
        playSound()
        vibrate()
    }

    fun release() {
        runCatching { pool?.release() }
        pool = null
        soundId = 0
    }

    companion object {
        /**
         * What is actually going to happen, for the settings page.
         *
         * Three-way on purpose. "On" with the system muted is not "working", and
         * a checkbox that claims otherwise is the reason people think an app is
         * broken when the phone is on silent.
         */
        enum class State { OFF, ON, MUTED_BY_SYSTEM, UNSUPPORTED }

        fun soundState(
            context: Context,
            enabled: Boolean,
        ): State = when {
            !Capabilities.hasSpeaker(context) -> State.UNSUPPORTED
            !enabled -> State.OFF
            Capabilities.systemTouchSound(context) == false -> State.MUTED_BY_SYSTEM
            else -> State.ON
        }

        fun hapticState(
            context: Context,
            enabled: Boolean,
        ): State = when {
            !Capabilities.hasVibrator(context) -> State.UNSUPPORTED
            !enabled -> State.OFF
            Capabilities.systemHapticFeedback(context) == false -> State.MUTED_BY_SYSTEM
            else -> State.ON
        }

        /**
         * Plays the platform's own touch sound for a view, unmodified.
         *
         * Kept for callers that want the system's choice rather than ours —
         * used when our clip failed to load, so the wall still gives the user
         * *some* feedback rather than going silent after the feature was turned
         * on.
         */
        fun platformClick(view: View) {
            view.playSoundEffect(SoundEffectConstants.CLICK)
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }
}
