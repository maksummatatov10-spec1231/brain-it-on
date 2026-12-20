package com.arena.inkbrain.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import android.os.SystemClock
import com.arena.inkbrain.R
import com.arena.inkbrain.data.Prefs
import kotlin.math.abs

/**
 * SoundPool for short effects + two preloaded MediaPlayers for the soundtrack.
 *
 * Everything here is non-blocking on purpose: the music is opened with
 * `prepareAsync()` and both tracks stay alive, so changing screens (and starting a
 * level) never stalls the UI thread — that used to be a visible freeze.
 */
class SoundEngine(private val context: Context, private val prefs: Prefs) {

    private val appContext: Context = context.applicationContext ?: context

    private val pool: SoundPool? = runCatching {
        SoundPool.Builder()
            .setMaxStreams(10)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .build()
    }.getOrNull()

    private val sounds = HashMap<String, Int>()
    private val players = HashMap<String, MediaPlayer>()
    private val lastPlay = HashMap<String, Long>()
    private val volumes = HashMap<String, Float>()
    private val appliedVolumes = HashMap<String, Float>()

    private var track: String? = null
    private var paused = false

    init {
        runCatching {
            val p = pool ?: return@runCatching
            sounds["draw"] = p.load(appContext, R.raw.sfx_draw, 1)
            sounds["solidify"] = p.load(appContext, R.raw.sfx_solidify, 1)
            sounds["hitSoft"] = p.load(appContext, R.raw.sfx_hit_soft, 1)
            sounds["hitHard"] = p.load(appContext, R.raw.sfx_hit_hard, 1)
            sounds["glass"] = p.load(appContext, R.raw.sfx_glass, 1)
            sounds["star"] = p.load(appContext, R.raw.sfx_star, 1)
            sounds["win"] = p.load(appContext, R.raw.sfx_win, 1)
            sounds["fail"] = p.load(appContext, R.raw.sfx_fail, 1)
            sounds["tap"] = p.load(appContext, R.raw.sfx_tap, 1)
            sounds["pop"] = p.load(appContext, R.raw.sfx_pop, 1)
            sounds["blocked"] = p.load(appContext, R.raw.sfx_blocked, 1)
        }
    }

    fun play(name: String, volume: Float = 1f, rate: Float = 1f) {
        if (!prefs.soundOn) return
        val p = pool ?: return
        val id = sounds[name] ?: return
        if (id == 0) return
        // collisions can fire dozens of times per second: keep the mixer calm
        val gap = when (name) {
            "hitSoft", "hitHard" -> 50L
            "tap" -> 35L
            "draw" -> 110L
            "blocked" -> 260L
            else -> 0L
        }
        if (gap > 0L) {
            val now = SystemClock.uptimeMillis()
            val last = lastPlay[name] ?: 0L
            if (now - last < gap) return
            lastPlay[name] = now
        }
        runCatching { p.play(id, volume, volume, 1, 0, rate.coerceIn(0.5f, 2f)) }
    }

    private fun ensurePlayer(which: String): MediaPlayer? {
        players[which]?.let { return it }
        val res = if (which == "menu") R.raw.music_menu else R.raw.music_game
        val created = runCatching {
            val afd = appContext.resources.openRawResourceFd(res) ?: return@runCatching null
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            afd.close()
            mp.isLooping = true
            mp.setVolume(0f, 0f)
            mp.prepareAsync()
            mp
        }.getOrNull()
        if (created != null) {
            players[which] = created
            volumes[which] = 0f
        }
        return created
    }

    /** Never blocks: the player is prepared in the background. */
    fun playMusic(which: String) {
        if (track != which) track = which
        ensurePlayer(which)
        // preload the other track so the next screen switch is instant
        ensurePlayer(if (which == "menu") "game" else "menu")
    }

    /**
     * Music fades. setVolume/isPlaying are binder round-trips, so they only happen when
     * the level actually moved - not every single frame.
     */
    fun update(dt: Float) {
        val step = dt * 1.6f
        for ((name, mp) in players) {
            val target = if (name == track && prefs.musicOn && !paused) 0.55f else 0f
            val cur = volumes[name] ?: 0f
            val next = if (abs(cur - target) < 0.005f) target else
                cur + (target - cur).coerceIn(-step, step)
            volumes[name] = next
            val applied = appliedVolumes[name] ?: -1f
            if (abs(applied - next) < 0.004f) continue
            appliedVolumes[name] = next
            runCatching { mp.setVolume(next, next) }
            if (next > 0.02f) {
                runCatching { if (!mp.isPlaying) mp.start() }
            } else {
                runCatching { if (mp.isPlaying) mp.pause() }
            }
        }
    }

    fun stopMusic() {
        track = null
        for (mp in players.values) runCatching { mp.release() }
        players.clear()
        volumes.clear()
    }

    fun onPause() {
        paused = true
        for (mp in players.values) runCatching { if (mp.isPlaying) mp.pause() }
    }

    fun onResume() {
        paused = false
    }

    fun release() {
        runCatching { pool?.release() }
        stopMusic()
    }
}
