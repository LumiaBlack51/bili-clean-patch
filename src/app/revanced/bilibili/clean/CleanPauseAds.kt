package app.revanced.bilibili.clean

import android.util.Log
import androidx.annotation.Keep
import app.revanced.bilibili.settings.Settings

/** The patch returns a NO_AD request result or null decoded data when filtering is enabled. */
object CleanPauseAds {
    @Keep @JvmStatic
    fun block(): Boolean = Settings.CleanAds().also {
        if (it) Log.i("BiliClean", "pause-ad blocked")
    }
}
