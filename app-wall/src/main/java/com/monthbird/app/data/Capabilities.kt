package com.monthbird.app.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaCodecList
import android.os.Build

/**
 * What this device can actually do.
 *
 * Separate from [DeviceProfile], which answers "how fast is it". This answers
 * "does it exist at all", and the two lead to different UI: a slow device gets
 * a lower motion setting, a device without a camera gets a disabled control.
 *
 * The distinction that matters most is **unsupported vs unauthorised**. They
 * look the same to a user ("it doesn't work") and need opposite responses:
 *
 *  - *Unsupported* is a fact about the hardware. Nothing the user can do will
 *    change it, so the control is disabled and says why. Asking for a
 *    permission that can never help is a dead end that looks like a bug.
 *  - *Unauthorised* is a decision the user can revisit. The control stays
 *    enabled and offers the request; disabling it would hide the only way to
 *    turn the feature on.
 *
 * This class only ever answers the first question. Permission state belongs
 * with whoever shows the control, because it can change while the app runs and
 * a cached "no" here would be wrong a second later.
 *
 * Every probe is a read: no permission is requested, nothing is opened, no
 * media session is created. A capabilities page must not change the device to
 * find out what the device is.
 */
object Capabilities {

    /**
     * Whether some activity can service an image pick.
     *
     * The wall ships on cheap panels and kiosk builds, and a kiosk image often
     * has no DocumentsUI at all. `ActivityResultContracts.GetContent()` and
     * `OpenMultipleDocuments()` both throw `ActivityNotFoundException` in that
     * case, which an unguarded `launch` turns into a crash — the picker is not
     * something the app can assume exists.
     */
    fun hasImagePicker(context: Context): Boolean = canResolve(
        context,
        Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*" },
    )

    /**
     * Whether a *document* picker exists, which is what multi-select needs.
     *
     * Checked separately from [hasImagePicker] because they are different
     * intents: a device can answer a single GET_CONTENT and have no
     * OPEN_DOCUMENT, and the screensaver picker uses the latter.
     */
    fun hasDocumentPicker(context: Context): Boolean = canResolve(
        context,
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        },
    )

    // ---- hardware -----------------------------------------------------------

    fun hasFrontCamera(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)

    fun hasRearCamera(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

    fun hasMicrophone(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)

    fun hasSpeaker(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUDIO_OUTPUT)

    /**
     * Whether the panel can vibrate at all.
     *
     * `FEATURE_AUDIO_OUTPUT` exists; there is no `FEATURE_VIBRATOR`. The only
     * honest answer comes from the service, and a `null` vibrator is a real
     * device state — a wall panel with no motor, which is most of them.
     */
    fun hasVibrator(context: Context): Boolean = runCatching {
        val vm = context.getSystemService(Context.VIBRATOR_SERVICE)
            as? android.os.Vibrator ?: return false
        vm.hasVibrator()
    }.getOrDefault(false)

    /**
     * The system's own touch-feedback switches.
     *
     * Three separate facts, and a feature that works "but not here" is almost
     * always one of them:
     *
     *  - sound effects: `SoundEffectConstants` are played by a View, and the
     *    framework itself suppresses them when this is off.
     *  - haptic feedback: same, for `performHapticFeedback`.
     *
     * Asked of `Settings.System` because that is where the value lives on all
     * the API levels in the matrix; `Settings.Secure` moved them in some
     * builds and reading one name is not portable.
     *
     * Returns null when the setting cannot be read, which is different from
     * "off": an unreadable system setting means we should not claim the wall is
     * muted, only that we cannot tell.
     */
    fun systemTouchSound(context: Context): Boolean? = readBoolSetting(
        context, android.provider.Settings.System.SOUND_EFFECTS_ENABLED,
    )

    fun systemHapticFeedback(context: Context): Boolean? = readBoolSetting(
        context, android.provider.Settings.System.HAPTIC_FEEDBACK_ENABLED,
    )

    private fun readBoolSetting(context: Context, name: String): Boolean? = runCatching {
        android.provider.Settings.System.getInt(context.contentResolver, name)
            ?.let { it != 0 }
    }.getOrNull()

    fun hasBluetooth(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)

    /**
     * Whether the panel has a gravity (or accelerometer) sensor.
     *
     * Asked of `SensorManager` rather than `hasSystemFeature`: gravity is a
     * sensor, and there is no `FEATURE_SENSOR_GRAVITY` constant. Accelerometer
     * is accepted as equivalent because it is what the framework uses to
     * derive gravity, and a panel that reports only that still rotates.
     *
     * A wall panel without one never rotates on its own, which is why the
     * forced-orientation setting exists; the settings page uses this to decide
     * whether to explain why that control is there.
     */
    fun hasGravitySensor(context: Context): Boolean = runCatching {
        val sm = context.getSystemService(Context.SENSOR_SERVICE)
            as? android.hardware.SensorManager ?: return false
        sm.getDefaultSensor(android.hardware.Sensor.TYPE_GRAVITY) != null ||
            sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) != null
    }.getOrDefault(false)

    // ---- media --------------------------------------------------------------

    /**
     * Whether an H.264 decoder exists.
     *
     * Asked of `MediaCodecList` rather than assumed from the API level: a
     * decoder is optional in practice, and a device that cannot decode the codec
     * we picked would fail at playback rather than at the capability check.
     *
     * `isHardwareAccelerated` is reported alongside the answer because a
     * software H.264 decoder on a 1 GB panel plays at a few frames a second,
     * which is "supported" and unusable. The caller decides what to do with
     * that.
     */
    fun hasH264Decoder(): Boolean = h264Decoder().isNotEmpty()

    /** True when at least one H.264 decoder claims hardware acceleration. */
    fun hasHardwareH264Decoder(): Boolean = h264Decoder().any {
        if (Build.VERSION.SDK_INT >= 29) it.isHardwareAccelerated else true
    }

    private fun h264Decoder(): List<android.media.MediaCodecInfo> = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
            !info.isEncoder && info.supportedTypes.any {
                it.equals("video/avc", ignoreCase = true)
            }
        }
    }.getOrDefault(emptyList())

    // ---- helpers ------------------------------------------------------------

    private fun canResolve(context: Context, intent: Intent): Boolean = runCatching {
        context.packageManager.queryIntentActivities(intent, 0).isNotEmpty()
    }.getOrDefault(false)

    /**
     * A short, stable list for a diagnostics page.
     *
     * Values only, no sentences: the wording belongs in strings so the same
     * list can be shown in either language, and so a translation change cannot
     * alter what the device reported.
     */
    fun summary(context: Context): Map<String, Boolean> = mapOf(
        "image_picker" to hasImagePicker(context),
        "document_picker" to hasDocumentPicker(context),
        "camera_front" to hasFrontCamera(context),
        "camera_rear" to hasRearCamera(context),
        "microphone" to hasMicrophone(context),
        "speaker" to hasSpeaker(context),
        "bluetooth" to hasBluetooth(context),
        "gravity_sensor" to hasGravitySensor(context),
        "h264_decoder" to hasH264Decoder(),
        "h264_hardware" to hasHardwareH264Decoder(),
        "vibrator" to hasVibrator(context),
        "system_touch_sound" to (systemTouchSound(context) ?: true),
    )
}
