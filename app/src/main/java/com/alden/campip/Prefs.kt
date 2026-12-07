package com.alden.campip

import android.content.Context

/** All user settings, stored in SharedPreferences. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("campip", Context.MODE_PRIVATE)

    var url: String
        get() = sp.getString("url", DEFAULT_URL) ?: DEFAULT_URL
        set(v) = sp.edit().putString("url", v.trim()).apply()

    var title: String
        get() = sp.getString("title", "") ?: ""
        set(v) = sp.edit().putString("title", v).apply()

    /** Camera sound level in percent, 0..200. Above 100 is a digital boost. */
    var volumePct: Int
        get() = sp.getInt("volume", 100)
        set(v) = sp.edit().putInt("volume", v.coerceIn(0, MAX_VOLUME)).apply()

    /** 0 = small, 1 = medium, 2 = large. */
    var size: Int
        get() = sp.getInt("size", 0)
        set(v) = sp.edit().putInt("size", v.mod(SIZES.size)).apply()

    /** 0 = top-left, 1 = top-right, 2 = bottom-left, 3 = bottom-right. */
    var corner: Int
        get() = sp.getInt("corner", 1)
        set(v) = sp.edit().putInt("corner", v.mod(CORNERS.size)).apply()

    var showStats: Boolean
        get() = sp.getBoolean("stats", false)
        set(v) = sp.edit().putBoolean("stats", v).apply()

    /** Delay target in ms: the player speeds up slightly when it falls further behind than this. */
    var targetDelayMs: Int
        get() = sp.getInt("target_delay", 250)
        set(v) = sp.edit().putInt("target_delay", v.coerceIn(100, 2000)).apply()

    /** Android key code of the remote button that toggles the camera; 0 = none chosen. */
    var triggerKey: Int
        get() = sp.getInt("trigger_key", 0)
        set(v) = sp.edit().putInt("trigger_key", v).apply()

    /** The user left the camera window open: keep it open across TV off/on and reboots. */
    var wantShowing: Boolean
        get() = sp.getBoolean("want_showing", false)
        set(v) = sp.edit().putBoolean("want_showing", v).apply()

    var startOnBoot: Boolean
        get() = sp.getBoolean("boot", true)
        set(v) = sp.edit().putBoolean("boot", v).apply()

    companion object {
        /** No camera until the user enters one (e.g. a go2rtc stream from Home Assistant). */
        const val DEFAULT_URL = ""
        const val MAX_VOLUME = 200
        const val CONTROL_PORT = 8766
        /** Window width as a fraction of the screen width. */
        val SIZES = floatArrayOf(0.18f, 0.25f, 0.33f)
        val SIZE_NAMES = arrayOf("Small", "Medium", "Large")
        val CORNERS = arrayOf("Top left", "Top right", "Bottom left", "Bottom right")
    }
}
