package app.airpodsconnect.ui

import android.content.Context
import app.airpodsconnect.service.Prefs
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.view.KeyEvent
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

enum class BeepSide { LEFT, RIGHT, BOTH }

/**
 * Loud locator tone played through the AirPods over normal Bluetooth audio.
 *
 * Apple's real "Play Sound" (and the case chime) goes through the Find My network and can't be
 * triggered from Android, so this only works while the buds are powered, out of the case and
 * connected to the phone as an audio device. It is very loud: it maxes the media volume while
 * playing and restores it afterwards.
 */
object FindBeeper {
    private const val RATE = 44_100

    /** True only while the user-confirmed loud beep is playing. */
    @Volatile var active = false

    /** True if the beep paused something that was playing, so it can be resumed when worn. */
    @Volatile var pausedByBeep = false

    fun bluetoothAudioConnected(ctx: Context): Boolean {
        val am = ctx.getSystemService(AudioManager::class.java)
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
    }

    /**
     * Plays until cancelled or [maxSeconds] elapses. Returns false (without any loud sound) if the
     * tone could not be routed to the AirPods, so it never blasts from the phone's own speaker.
     */
    suspend fun play(ctx: Context, side: BeepSide, maxSeconds: Int = 30): Boolean = withContext(Dispatchers.Default) {
        val am = ctx.getSystemService(AudioManager::class.java)
        val bt = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        } ?: return@withContext false
        // If ear detection is live and says a bud is in an ear, never play.
        if (app.airpodsconnect.ble.EarState.anyInEar) return@withContext false

        val bursts = listOf(burst(2093.0, side), burst(2637.0, side)) // alternating two-tone chirp
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(format)
            .setBufferSizeInBytes(
                AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT) * 2,
            )
            .build()
        track.setPreferredDevice(bt)
        var focus: AudioFocusRequest? = null
        val oldVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        var raised = false
        try {
            // Start silent and confirm the route before raising the volume.
            track.setVolume(0f)
            track.play()
            track.write(ShortArray(RATE / 5 * 2), 0, RATE / 5 * 2)
            val routed = track.routedDevice?.type
            if (routed != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && routed != AudioDeviceInfo.TYPE_BLE_HEADSET) {
                return@withContext false
            }
            // Route confirmed, so the beep will happen: stop anything else that is playing. Taking
            // exclusive audio focus makes well-behaved apps pause, and the explicit media PAUSE key
            // makes them stay paused (not auto-resume) after the beep ends.
            val wasPlaying = am.isMusicActive
            focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setOnAudioFocusChangeListener { }
                .build()
                .also { am.requestAudioFocus(it) }
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
            if (wasPlaying) pausedByBeep = true
            // Remember the real volume on disk first so it can be restored even if we get killed.
            Prefs.setBeepRestoreVolume(ctx, oldVolume)
            active = true
            am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
            raised = true
            track.setVolume(1f)
            val end = System.currentTimeMillis() + maxSeconds * 1000L
            var i = 0
            while (isActive && System.currentTimeMillis() < end) {
                val b = bursts[i++ % bursts.size]
                track.write(b, 0, b.size) // blocking write paces the loop
            }
            true
        } finally {
            runCatching { track.stop() }
            track.release()
            if (raised) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, oldVolume, 0)
                Prefs.setBeepRestoreVolume(ctx, -1)
            }
            active = false
            focus?.let { am.abandonAudioFocusRequest(it) }
        }
    }

    /** 180 ms tone + 120 ms gap, interleaved stereo, silent on the side(s) not requested. */
    private fun burst(freq: Double, side: BeepSide): ShortArray {
        val toneFrames = RATE * 180 / 1000
        val gapFrames = RATE * 120 / 1000
        val out = ShortArray((toneFrames + gapFrames) * 2)
        val fade = RATE * 10 / 1000
        for (i in 0 until toneFrames) {
            val env = minOf(1.0, i / fade.toDouble(), (toneFrames - i) / fade.toDouble())
            val v = (sin(2 * PI * freq * i / RATE) * env * 0.95 * Short.MAX_VALUE).toInt().toShort()
            if (side != BeepSide.RIGHT) out[2 * i] = v
            if (side != BeepSide.LEFT) out[2 * i + 1] = v
        }
        return out
    }
}

fun CoroutineScope.launchBeep(ctx: Context, side: BeepSide, onDone: (played: Boolean) -> Unit): Job =
    launch {
        var played = false
        try {
            played = FindBeeper.play(ctx, side)
        } finally {
            onDone(played)
        }
    }
