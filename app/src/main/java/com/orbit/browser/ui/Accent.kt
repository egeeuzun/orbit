package com.orbit.browser.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.orbit.browser.R
import com.orbit.browser.data.Prefs

/**
 * Seçilebilen vurgu renkleri. Renk, etkinlik temasının `orbitAccent*`
 * niteliklerinin üzerine yazılır; arayüz rengi yalnızca bu niteliklerden okur.
 * Etkinlikler `super.onCreate`den sonra şişirdiği için [install] yeterlidir.
 */
enum class Accent(val key: String, val title: Int, val color: Int, private val overlay: Int) {
    BLUE("blue", R.string.accent_blue, R.color.orbit_primary, 0),
    RED("red", R.string.accent_red, R.color.accent_red, R.style.Accent_Red),
    ROSE("rose", R.string.accent_rose, R.color.accent_rose, R.style.Accent_Rose),
    PINK("pink", R.string.accent_pink, R.color.accent_pink, R.style.Accent_Pink),
    FUCHSIA("fuchsia", R.string.accent_fuchsia, R.color.accent_fuchsia, R.style.Accent_Fuchsia),
    PURPLE("purple", R.string.accent_purple, R.color.accent_purple, R.style.Accent_Purple),
    VIOLET("violet", R.string.accent_violet, R.color.accent_violet, R.style.Accent_Violet),
    INDIGO("indigo", R.string.accent_indigo, R.color.accent_indigo, R.style.Accent_Indigo),
    SKY("sky", R.string.accent_sky, R.color.accent_sky, R.style.Accent_Sky),
    CYAN("cyan", R.string.accent_cyan, R.color.accent_cyan, R.style.Accent_Cyan),
    TEAL("teal", R.string.accent_teal, R.color.accent_teal, R.style.Accent_Teal),
    EMERALD("emerald", R.string.accent_emerald, R.color.accent_emerald, R.style.Accent_Emerald),
    GREEN("green", R.string.accent_green, R.color.accent_green, R.style.Accent_Green),
    LIME("lime", R.string.accent_lime, R.color.accent_lime, R.style.Accent_Lime),
    YELLOW("yellow", R.string.accent_yellow, R.color.accent_yellow, R.style.Accent_Yellow),
    AMBER("amber", R.string.accent_amber, R.color.accent_amber, R.style.Accent_Amber),
    ORANGE("orange", R.string.accent_orange, R.color.accent_orange, R.style.Accent_Orange),
    BROWN("brown", R.string.accent_brown, R.color.accent_brown, R.style.Accent_Brown),
    SLATE("slate", R.string.accent_slate, R.color.accent_slate, R.style.Accent_Slate),
    MONO("mono", R.string.accent_mono, R.color.accent_mono, R.style.Accent_Mono);

    companion object {
        fun of(prefs: Prefs): Accent = values().firstOrNull { it.key == prefs.accent } ?: BLUE

        fun install(app: Application) = app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                val overlay = of(Prefs(activity)).overlay
                if (overlay != 0) activity.theme.applyStyle(overlay, true)
            }
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
