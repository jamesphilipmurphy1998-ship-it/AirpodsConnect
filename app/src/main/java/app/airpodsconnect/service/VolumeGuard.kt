package app.airpodsconnect.service

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.airpodsconnect.ui.FindBeeper

/** Keeps AirPods from ever starting at a dangerous volume. */
object VolumeGuard {
    private const val TAG = "VolumeGuard"
    private const val SAFE_FRACTION = 0.25
    private val handler = Handler(Looper.getMainLooper())

    /**
     * Called when the AirPods connect. Android may restore a remembered (possibly max) volume a
     * moment after connecting, so cap several times over the first seconds. Never raises volume.
     */
    fun capOnConnect(ctx: Context) {
        if (!Prefs.safeVolumeEnabled(ctx)) return
        val app = ctx.applicationContext
        for (delay in longArrayOf(0, 300, 1000, 2500, 5000)) {
            handler.postDelayed({ capNow(app) }, delay)
        }
    }

    /** Cap right now (used before resuming playback into freshly worn AirPods). */
    fun capImmediately(ctx: Context) {
        if (Prefs.safeVolumeEnabled(ctx)) capNow(ctx.applicationContext)
    }

    private fun capNow(ctx: Context) {
        if (FindBeeper.active) return // the user-confirmed loud beep is playing
        val am = ctx.getSystemService(AudioManager::class.java)
        val limit = (am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * SAFE_FRACTION).toInt().coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (cur > limit) {
            Log.d(TAG, "capping media volume $cur -> $limit")
            am.setStreamVolume(AudioManager.STREAM_MUSIC, limit, 0)
        }
    }

    /** If the app was killed during the loud beep, put the user's volume back. */
    fun restoreAfterCrash(ctx: Context) {
        if (FindBeeper.active) return
        val saved = Prefs.beepRestoreVolume(ctx)
        if (saved >= 0) {
            val am = ctx.getSystemService(AudioManager::class.java)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, saved, 0)
            Prefs.setBeepRestoreVolume(ctx, -1)
            Log.d(TAG, "restored volume $saved after interrupted beep")
        }
    }
}
