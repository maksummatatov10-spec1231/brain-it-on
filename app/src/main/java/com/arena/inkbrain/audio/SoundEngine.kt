package com.arena.inkbrain.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import com.arena.inkbrain.R
import com.arena.inkbrain.data.Prefs
import kotlin.math.abs

/**
 * SoundPool for short effects + a looping MediaPlayer for the soundtrack.
 */
class SoundEngine(private val context: Context, private val prefs: Prefs) {

    private val pool: SoundPool = SoundPool.Builder()
        .setMaxStreams(10)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        .build()

    private val sounds = HashMap<String, Int>()
    private var player: MediaPlayer? = null
    private var track: String? = null
    private var musicTarget = 0f
    private var musicVolume = 0f
    private var paused = false

    init {
        sounds["draw"] = pool.load(context, R.raw.sfx_draw, 1)
        sounds["solidify"] = pool.load(context, R.raw.sfx_solidify, 1)
        sounds["hitSoft"] = pool.load(context, R.raw.sfx_hit_soft, 1)
        sounds["hitHard"] = pool.load(context, R.raw.sfx_hit_hard, 1)
        sounds["glass"] = pool.load(context, R.raw.sfx_glass, 1)
        sounds["star"] = pool.load(context, R.raw.sfx_star, 1)
        sounds["win"] = pool.load(context, R.raw.sfx_win, 1)
        sounds["fail"] = pool.load(context, R.raw.sfx_fail, 1)
        sounds["tap"] = pool.load(context, R.raw.sfx_tap, 1)
        sounds["pop"] = pool.load(context, R.raw.sfx_pop, 1)
        sounds["blocked"] = pool.load(context, R.raw.sfx_blocked, 1)
    }

    fun play(name: String, volume: Float = 1f, rate: Float = 1f) {
        if (!prefs.soundOn) return
        val id = sounds[name] ?: return
        pool.play(id, volume, volume, 1, 0, rate.coerceIn(0.5f, 2f))
    }

    fun playMusic(which: String) {
        if (track == which && player != null) {
            musicTarget = if (prefs.musicOn) 0.55f else 0f
            return
        }
        track = which
        player?.release()
        player = null
        val res = if (which == "menu") R.raw.music_menu else R.raw.music_game
        player = MediaPlayer.create(context, res)?.apply {
            isLooping = true
            setVolume(0f, 0f)
            runCatching { start() }
        }
        musicTarget = if (prefs.musicOn) 0.55f else 0f
        musicVolume = 0f
    }

    fun update(dt: Float) {
        musicTarget = if (prefs.musicOn && !paused) 0.55f else 0f
        val step = dt * 1.6f
        if (abs(musicVolume - musicTarget) < 0.01f) {
            musicVolume = musicTarget
        } else {
            musicVolume += (musicTarget - musicVolume).coerceIn(-step, step)
        }
        player?.let { mp ->
            runCatching { mp.setVolume(musicVolume, musicVolume) }
            if (musicVolume <= 0.005f && paused) {
                runCatching { if (mp.isPlaying) mp.pause() else Unit }
            } else if (!paused && musicVolume > 0.005f) {
                runCatching { if (!mp.isPlaying) mp.start() else Unit }
            }
            Unit
        }
    }

    fun stopMusic() {
        musicTarget = 0f
        musicVolume = 0f
        player?.release()
        player = null
        track = null
    }

    fun onPause() {
        paused = true
        player?.let { runCatching { if (it.isPlaying) it.pause() else Unit } }
    }

    fun onResume() {
        paused = false
        player?.let { mp ->
            runCatching {
                mp.setVolume(0f, 0f)
                if (!mp.isPlaying) mp.start() else Unit
            }
        }
    }

    fun release() {
        pool.release()
        player?.release()
        player = null
    }
}
