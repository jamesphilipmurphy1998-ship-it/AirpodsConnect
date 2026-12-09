package app.airpodsconnect.service

import android.content.Context

object Prefs {
    private const val FILE = "prefs"
    private const val KEY_POPUP = "popup_enabled"

    fun popupEnabled(ctx: Context) =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_POPUP, false)

    fun setPopupEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_POPUP, enabled).apply()
    }
}
