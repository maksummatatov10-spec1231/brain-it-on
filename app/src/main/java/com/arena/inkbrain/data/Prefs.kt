package com.arena.inkbrain.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Tiny persistence layer: stars, best times, unlocks and player settings.
 */
class Prefs(context: Context) {

    private val sp: SharedPreferences =
        context.getSharedPreferences("inkbrain_prefs", Context.MODE_PRIVATE)

    var musicOn: Boolean
        get() = sp.getBoolean("music", true)
        set(value) = sp.edit().putBoolean("music", value).apply()

    var soundOn: Boolean
        get() = sp.getBoolean("sound", true)
        set(value) = sp.edit().putBoolean("sound", value).apply()

    /** Beta friendliness: every level is playable from the start by default. */
    var unlockAll: Boolean
        get() = sp.getBoolean("unlock_all", true)
        set(value) = sp.edit().putBoolean("unlock_all", value).apply()

    /** null = follow the system language. */
    var language: String?
        get() = sp.getString("lang", null)
        set(value) = sp.edit().putString("lang", value).apply()

    var lastLevelId: Int
        get() = sp.getInt("last_level", 1)
        set(value) = sp.edit().putInt("last_level", value).apply()

    fun stars(levelId: Int): Int = sp.getInt("stars_$levelId", 0)

    fun setStars(levelId: Int, stars: Int) {
        if (stars > this.stars(levelId)) {
            sp.edit().putInt("stars_$levelId", stars).apply()
        }
    }

    fun bestTime(levelId: Int): Float = sp.getFloat("best_$levelId", 0f)

    fun setBestTime(levelId: Int, seconds: Float) {
        val current = bestTime(levelId)
        if (current <= 0f || seconds < current) {
            sp.edit().putFloat("best_$levelId", seconds).apply()
        }
    }

    fun totalStars(levelIds: List<Int>): Int = levelIds.sumOf { stars(it) }

    fun resetProgress() {
        val editor = sp.edit()
        for (key in sp.all.keys) {
            if (key.startsWith("stars_") || key.startsWith("best_")) editor.remove(key)
        }
        editor.putInt("last_level", 1)
        editor.apply()
    }
}
