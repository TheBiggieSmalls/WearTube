package com.wateruse.weartube.data

import android.content.Context
import android.content.SharedPreferences

object Settings {
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences("weartube", Context.MODE_PRIVATE)
    }

    /** 0 = Auto (prefer muxed 360p), else preferred adaptive height (144/240/360/480). */
    var preferredHeight: Int
        get() = prefs.getInt("preferredHeight", 0)
        set(v) { prefs.edit().putInt("preferredHeight", v).apply() }

    var autoplayNext: Boolean
        get() = prefs.getBoolean("autoplayNext", true)
        set(v) { prefs.edit().putBoolean("autoplayNext", v).apply() }

    const val SPEED_OFF = 0
    const val SPEED_ON_VIDEO = 1
    const val SPEED_IN_MENU = 2

    var speedButton: Int
        get() = prefs.getInt("speedButton", SPEED_ON_VIDEO)
        set(v) { prefs.edit().putInt("speedButton", v).apply() }

    /** Player screen brightness 0..1; negative = follow the watch. */
    var brightness: Float
        get() = prefs.getFloat("brightness", -1f)
        set(v) { prefs.edit().putFloat("brightness", v).apply() }

    var forYouHintSeen: Boolean
        get() = prefs.getBoolean("forYouHintSeen", false)
        set(v) { prefs.edit().putBoolean("forYouHintSeen", v).apply() }

    var audioOnly: Boolean
        get() = prefs.getBoolean("audioOnly", false)
        set(v) { prefs.edit().putBoolean("audioOnly", v).apply() }
}
