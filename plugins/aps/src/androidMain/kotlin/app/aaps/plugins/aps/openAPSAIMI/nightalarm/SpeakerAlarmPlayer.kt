package app.aaps.plugins.aps.openAPSAIMI.nightalarm

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioRouting
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.ui.rawRes
import app.aaps.plugins.aps.nightalarm.NightAlarmConfig
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.math.roundToInt

/**
 * Dedicated alarm audio player engineered for sleeping with Bluetooth/TWS headphones:
 * - Always uses `AudioAttributes.USAGE_ALARM` + `CONTENT_TYPE_SONIFICATION` (independent of media volume).
 * - Requests transient `AudioFocusRequest`.
 * - When `forceSpeakerWithBluetooth` is enabled, pins `MediaPlayer.setPreferredDevice()` to
 *   `TYPE_BUILTIN_SPEAKER_SAFE` (fallback `TYPE_BUILTIN_SPEAKER`) and monitors actual routing via
 *   `AudioRouting.OnRoutingChangedListener` and `AudioDeviceCallback` (re-pinning when BT connects/disconnects).
 * - Optionally boosts `STREAM_ALARM` volume to `targetAlarmVolumePercent` (with DND policy check and
 *   `SecurityException` guard) and **always restores** the previous volume on [stop].
 * - Starts immediately at full player volume (no 3-second silent delay or slow ramp).
 */
@SingleIn(AppScope::class)
class SpeakerAlarmPlayer @Inject constructor(
    private val context: Context,
    private val aapsLogger: AAPSLogger
) {
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager get() = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val notificationManager get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    // --- Main-looper-confined state ---
    private var player: MediaPlayer? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var savedAlarmVolume: Int? = null
    private var activeForceSpeaker: Boolean = true
    @Volatile private var activeTestMode: Boolean = false
    private var routingListener: AudioRouting.OnRoutingChangedListener? = null
    private var deviceCallback: AudioDeviceCallback? = null
    private var onTestFinishedCallback: (() -> Unit)? = null
    private var lastRoutedDeviceDesc: String = "idle"

    private val testStopRunnable = Runnable {
        if (!activeTestMode) return@Runnable
        val cb = onTestFinishedCallback
        doStop()
        cb?.invoke()
    }

    fun isPlaying(): Boolean = player != null

    fun isTestPlaying(): Boolean = activeTestMode && player != null

    fun lastRoutedDevice(): String = lastRoutedDeviceDesc

    private var onStarted: (() -> Unit)? = null
    private var started = false

    private fun reportStarted() {
        started = true
        val callback = onStarted
        onStarted = null
        callback?.invoke()
    }

    fun stopReal() {
        handler.post { if (!activeTestMode) doStop() }
    }

    fun start(config: NightAlarmConfig, onPlaying: () -> Unit = {}) {
        handler.post {
            handler.removeCallbacks(testStopRunnable)
            val finishedTest = onTestFinishedCallback
            onTestFinishedCallback = null
            activeTestMode = false
            finishedTest?.invoke()
            onStarted = onPlaying
            doStart(config)
        }
    }

    fun startTest(
        config: NightAlarmConfig,
        durationMs: Long = DEFAULT_TEST_DURATION_MS,
        onFinished: (() -> Unit)? = null
    ) {
        handler.post {
            handler.removeCallbacks(testStopRunnable)
            if (player != null && !activeTestMode) {
                onFinished?.invoke()
                return@post
            }
            activeTestMode = true
            onTestFinishedCallback = onFinished
            doStart(config)
            handler.postDelayed(testStopRunnable, durationMs.coerceIn(2_000L, 20_000L))
        }
    }

    fun stopTest() {
        handler.post { if (activeTestMode) doStop() }
    }

    fun stop() {
        handler.post { doStop() }
    }

    private fun doStart(config: NightAlarmConfig) {
        // Already playing? Just re-check speaker routing in case BT state changed.
        player?.let { existing ->
            activeForceSpeaker = config.forceSpeakerWithBluetooth
            if (activeForceSpeaker) applyPreferredSpeaker(existing)
            if (started) reportStarted()
            return
        }

        activeForceSpeaker = config.forceSpeakerWithBluetooth

        if (config.autoBoostAlarmVolume) {
            boostAlarmVolumeIfAllowed(config.targetAlarmVolumePercent)
        }

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        requestAlarmAudioFocus(audioAttrs)

        try {
            val mp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                MediaPlayer(context.createAttributionContext("aapsAudio"))
            } else {
                MediaPlayer()
            }
            mp.setAudioAttributes(audioAttrs)

            val soundRes = AlarmSound.ALARM.rawRes
            val afd = context.resources.openRawResourceFd(soundRes) ?: run {
                aapsLogger.error(LTag.NOTIFICATION, "SpeakerAlarmPlayer: unable to open raw alarm resource")
                mp.release()
                restoreAlarmVolume()
                abandonAlarmAudioFocus()
                return
            }
            mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            afd.close()

            mp.isLooping = true
            mp.setVolume(1f, 1f)

            if (activeForceSpeaker) {
                applyPreferredSpeaker(mp)
            }

            attachRoutingAndDeviceMonitors(mp)

            mp.setOnPreparedListener { prepared ->
                if (player === prepared) {
                    if (activeForceSpeaker) applyPreferredSpeaker(prepared)
                    try {
                        prepared.start()
                    } catch (e: IllegalStateException) {
                        aapsLogger.error(LTag.NOTIFICATION, "SpeakerAlarmPlayer: start failed", e)
                        doStop()
                        return@setOnPreparedListener
                    }
                    reportStarted()
                    logCurrentRouting(prepared, "onPrepared")
                } else {
                    prepared.release()
                }
            }
            mp.setOnErrorListener { failed, what, extra ->
                if (player !== failed) return@setOnErrorListener true
                aapsLogger.error(LTag.NOTIFICATION, "SpeakerAlarmPlayer: MediaPlayer error what=$what extra=$extra")
                doStop()
                true
            }

            player = mp
            mp.prepareAsync()
        } catch (e: Exception) {
            aapsLogger.error(LTag.NOTIFICATION, "SpeakerAlarmPlayer: failed to start alarm audio", e)
            doStop()
        }
    }

    private fun doStop() {
        started = false
        onStarted = null
        handler.removeCallbacks(testStopRunnable)
        onTestFinishedCallback = null
        activeTestMode = false

        detachMonitors()

        player?.let { mp ->
            try {
                if (mp.isPlaying) mp.stop()
            } catch (_: IllegalStateException) {
                // Already stopped/released
            }
            try {
                mp.release()
            } catch (_: Exception) {
                // Ignore release error
            }
        }
        player = null
        lastRoutedDeviceDesc = "idle"

        abandonAlarmAudioFocus()
        restoreAlarmVolume()
    }

    private fun findBuiltInSpeaker(): AudioDeviceInfo? {
        return try {
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE }
                ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        } catch (e: Exception) {
            aapsLogger.warn(LTag.NOTIFICATION, "SpeakerAlarmPlayer: failed to enumerate audio outputs: ${e.message}")
            null
        }
    }

    private fun applyPreferredSpeaker(mp: MediaPlayer) {
        val speaker = findBuiltInSpeaker()
        if (speaker == null) {
            aapsLogger.warn(LTag.NOTIFICATION, "SpeakerAlarmPlayer: no built-in speaker found; leaving default routing")
            return
        }
        try {
            val ok = mp.setPreferredDevice(speaker)
            aapsLogger.info(
                LTag.NOTIFICATION,
                "SpeakerAlarmPlayer: setPreferredDevice(type=${speaker.type}, name=${speaker.productName}) -> $ok"
            )
        } catch (e: Exception) {
            aapsLogger.warn(LTag.NOTIFICATION, "SpeakerAlarmPlayer: setPreferredDevice failed: ${e.message}")
        }
    }

    private fun attachRoutingAndDeviceMonitors(mp: MediaPlayer) {
        val rListener = AudioRouting.OnRoutingChangedListener { routing ->
            val current = player ?: return@OnRoutingChangedListener
            if (routing === current) {
                logCurrentRouting(current, "onRoutingChanged")
                val routed = current.routedDevice
                if (
                    activeForceSpeaker &&
                    routed != null &&
                    routed.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER &&
                    routed.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE
                ) {
                    aapsLogger.warn(
                        LTag.NOTIFICATION,
                        "SpeakerAlarmPlayer: alarm routed to non-speaker type=${routed.type}, retrying built-in speaker"
                    )
                    applyPreferredSpeaker(current)
                }
            }
        }
        routingListener = rListener
        try {
            mp.addOnRoutingChangedListener(rListener, handler)
        } catch (e: Exception) {
            aapsLogger.warn(LTag.NOTIFICATION, "SpeakerAlarmPlayer: addOnRoutingChangedListener failed: ${e.message}")
        }

        val devCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                val current = player ?: return
                if (activeForceSpeaker) {
                    aapsLogger.debug(LTag.NOTIFICATION, "SpeakerAlarmPlayer: audio device added, re-pinning speaker")
                    applyPreferredSpeaker(current)
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                val current = player ?: return
                if (activeForceSpeaker) {
                    applyPreferredSpeaker(current)
                }
            }
        }
        deviceCallback = devCallback
        try {
            audioManager.registerAudioDeviceCallback(devCallback, handler)
        } catch (e: Exception) {
            aapsLogger.warn(LTag.NOTIFICATION, "SpeakerAlarmPlayer: registerAudioDeviceCallback failed: ${e.message}")
        }
    }

    private fun detachMonitors() {
        routingListener?.let { listener ->
            try {
                player?.removeOnRoutingChangedListener(listener)
            } catch (_: Exception) {
            }
        }
        routingListener = null

        deviceCallback?.let { cb ->
            try {
                audioManager.unregisterAudioDeviceCallback(cb)
            } catch (_: Exception) {
            }
        }
        deviceCallback = null
    }

    private fun logCurrentRouting(mp: MediaPlayer, tag: String) {
        try {
            val single = mp.routedDevice
            val desc = if (single != null) "type=${single.type}(${single.productName})" else "null"
            lastRoutedDeviceDesc = desc
            aapsLogger.info(LTag.NOTIFICATION, "SpeakerAlarmPlayer [$tag]: routedDevice=$desc")
        } catch (e: Exception) {
            aapsLogger.debug(LTag.NOTIFICATION, "SpeakerAlarmPlayer [$tag]: unable to read routedDevice: ${e.message}")
        }
    }

    private fun requestAlarmAudioFocus(audioAttrs: AudioAttributes) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(audioAttrs)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(false)
                .build()
            audioFocusRequest = req
            try {
                audioManager.requestAudioFocus(req)
            } catch (e: Exception) {
                aapsLogger.warn(LTag.NOTIFICATION, "SpeakerAlarmPlayer: requestAudioFocus failed: ${e.message}")
            }
        }
    }

    private fun abandonAlarmAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { req ->
                try {
                    audioManager.abandonAudioFocusRequest(req)
                } catch (_: Exception) {
                }
            }
            audioFocusRequest = null
        }
    }

    private fun boostAlarmVolumeIfAllowed(targetPercent: Int) {
        try {
            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
            val desiredVol = ((maxVol * targetPercent.coerceIn(30, 100)) / 100.0).roundToInt().coerceIn(1, maxVol)
            if (currentVol >= desiredVol) return

            if (!notificationManager.isNotificationPolicyAccessGranted) {
                aapsLogger.info(
                    LTag.NOTIFICATION,
                    "SpeakerAlarmPlayer: Notification Policy access not granted; attempting STREAM_ALARM boost safely"
                )
            }

            if (savedAlarmVolume == null) {
                savedAlarmVolume = currentVol
            }
            audioManager.setStreamVolume(AudioManager.STREAM_ALARM, desiredVol, 0)
            aapsLogger.info(LTag.NOTIFICATION, "SpeakerAlarmPlayer: boosted STREAM_ALARM $currentVol -> $desiredVol / $maxVol")
        } catch (e: SecurityException) {
            aapsLogger.warn(LTag.NOTIFICATION, "SpeakerAlarmPlayer: STREAM_ALARM boost blocked by DND/policy: ${e.message}")
            savedAlarmVolume = null
        } catch (e: Exception) {
            aapsLogger.warn(LTag.NOTIFICATION, "SpeakerAlarmPlayer: STREAM_ALARM boost failed: ${e.message}")
            savedAlarmVolume = null
        }
    }

    private fun restoreAlarmVolume() {
        val previous = savedAlarmVolume ?: return
        savedAlarmVolume = null
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_ALARM, previous, 0)
            aapsLogger.info(LTag.NOTIFICATION, "SpeakerAlarmPlayer: restored STREAM_ALARM -> $previous")
        } catch (e: SecurityException) {
            aapsLogger.warn(LTag.NOTIFICATION, "SpeakerAlarmPlayer: STREAM_ALARM restore blocked by policy: ${e.message}")
        } catch (e: Exception) {
            aapsLogger.warn(LTag.NOTIFICATION, "SpeakerAlarmPlayer: STREAM_ALARM restore failed: ${e.message}")
        }
    }

    companion object {
        const val DEFAULT_TEST_DURATION_MS = 8_000L
    }
}
