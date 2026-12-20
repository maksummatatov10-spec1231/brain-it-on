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
 *
 * Every audio call is defensive: on devices (or test environments) where the audio
 * stack is unavailable the game must keep running silently instead of crashing.
 */
class SoundEngine(private val context: Context, private val prefs: Prefs) {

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
    private var player: MediaPlayer? = null
    private var track: String? = null
    private var musicTarget = 0f
    private var musicVolume = 0f
    private var paused = false

    init {
        runCatching {
            val p = pool ?: return@runCatching
            sounds["draw"] = p.load(context, R.raw.sfx_draw, 1)
            sounds["solidify"] = p.load(context, R.raw.sfx_solidify, 1)
            sounds["hitSoft"] = p.load(context, R.raw.sfx_hit_soft, 1)
            sounds["hitHard"] = p.load(context, R.raw.sfx_hit_hard, 1)
            sounds["glass"] = p.load(context, R.raw.sfx_glass, 1)
            sounds["star"] = p.load(context, R.raw.sfx_star, 1)
            sounds["win"] = p.load(context, R.raw.sfx_win, 1)
            sounds["fail"] = p.load(context, R.raw.sfx_fail, 1)
            sounds["tap"] = p.load(context, R.raw.sfx_tap, 1)
            sounds["pop"] = p.load(context, R.raw.sfx_pop, 1)
            sounds["blocked"] = p.load(context, R.raw.sfx_blocked, 1)
        }
    }

    fun play(name: String, volume: Float = 1f, rate: Float = 1f) {
        if (!prefs.soundOn) return
        val p = pool ?: return
        val id = sounds[name] ?: return
        if (id == 0) return
        runCatching { p.play(id, volume, volume, 1, 0, rate.coerceIn(0.5f, 2f)) }
    }

    fun playMusic(which: String) {
        if (track == which && player != null) {
            musicTarget = if (prefs.musicOn) 0.55f else 0f
            return
        }
        track = which
        runCatching { player?.release() }
        player = null
        val res = if (which == "menu") R.raw.music_menu else R.raw.music_game
        player = runCatching {
            MediaPlayer.create(context, res)?.apply {
                isLooping = true
                setVolume(0f, 0f)
                start()
            }
        }.getOrNull()
        musicTarget = if (prefs.musicOn) 0.55f else 0f
        musicVolume = 0f
    }

    fun update(dt: Float) {
        musicTarget = if (prefs.musicOn && !paused) 0.55f else 0f
        val step = dt * 1.6f
        musicVolume = if (abs(musicVolume - musicTarget) < 0.01f) {
            musicTarget
        } else {
            musicVolume + (musicTarget - musicVolume).coerceIn(-step, step)
        }
        val mp = player ?: return
        runCatching { mp.setVolume(musicVolume, musicVolume) }
        if (musicVolume <= 0.005f && paused) {
            runCatching { if (mp.isPlaying) mp.pause() else Unit }
        } else if (!paused && musicVolume > 0.005f) {
            runCatching { if (!mp.isPlaying) mp.start() else Unit }
        }
    }

    fun stopMusic() {
        musicTarget = 0f
        musicVolume = 0f
        runCatching { player?.release() }
        player = null
        track = null
    }

    fun onPause() {
        paused = true
        runCatching { player?.let { if (it.isPlaying) it.pause() } }
    }

    fun onResume() {
        paused = false
        runCatching {
            player?.let {
                it.setVolume(0f, 0f)
                if (!it.isPlaying) it.start()
            }
        }
    }

    fun release() {
        runCatching { pool?.release() }
        runCatching { player?.release() }
        player = null
    }
}
