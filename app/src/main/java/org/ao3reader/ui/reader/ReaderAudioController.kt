package org.ao3reader.ui.reader

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.ao3reader.core.model.ParsedAudio

/** Owns the single audio stream for one reader session. */
class ReaderAudioController(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setOnAudioFocusChangeListener { change ->
            if (change != AudioManager.AUDIOFOCUS_GAIN) pause()
        }.build()
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { pause() }
    }
    private var noisyRegistered = false
    var active by mutableStateOf<ParsedAudio?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf(false)
        private set
    var positionMs by mutableStateOf(0)
        private set
    var durationMs by mutableStateOf(0)
        private set
    var loopEnabled by mutableStateOf(false)
        private set

    private var player: MediaPlayer? = null
    private var generation = 0
    private var sourceIndex = 0
    private var allowStart = false

    fun toggle(audio: ParsedAudio) {
        if (active == audio && player != null) {
            if (loading) { allowStart = !allowStart; return }
            val current = player ?: return
            if (runCatching { current.isPlaying }.getOrDefault(false)) pause() else {
                allowStart = true
                startPrepared(current)
            }
            return
        }
        stop()
        active = audio
        allowStart = true
        loopEnabled = audio.loop
        sourceIndex = 0
        prepareNext(generation)
    }

    private fun prepareNext(token: Int) {
        val audio = active ?: return
        playing = false
        positionMs = 0
        durationMs = 0
        val source = audio.sources.getOrNull(sourceIndex++) ?: run { loading = false; error = true; return }
        loading = true
        error = false
        val next = MediaPlayer()
        player = next
        runCatching {
            next.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            next.setDataSource(source.url)
            next.isLooping = loopEnabled
            next.setOnPreparedListener {
                if (token != generation || player !== it) return@setOnPreparedListener
                loading = false
                durationMs = runCatching { it.duration }.getOrDefault(0)
                if (allowStart) startPrepared(it)
            }
            next.setOnCompletionListener { if (token == generation && player === it) { playing = false; positionMs = 0 } }
            next.setOnErrorListener { _, _, _ ->
                if (token == generation && player === next) {
                    runCatching { next.release() }
                    player = null
                    prepareNext(token)
                }
                true
            }
            next.prepareAsync()
        }.onFailure {
            runCatching { next.release() }
            player = null
            prepareNext(token)
        }
    }

    fun refresh() { positionMs = runCatching { player?.currentPosition ?: 0 }.getOrDefault(0) }
    fun seek(fraction: Float) {
        val duration = durationMs
        if (duration > 0) runCatching { player?.seekTo((duration * fraction.coerceIn(0f, 1f)).toInt()) }
        refresh()
    }
    fun pause() { allowStart = false; runCatching { player?.pause() }; playing = false }
    private fun startPrepared(current: MediaPlayer) {
        error = runCatching { start(current) }.isFailure
    }

    private fun start(current: MediaPlayer) {
        check(audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        if (!noisyRegistered) {
            appContext.registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            noisyRegistered = true
        }
        current.start()
        playing = true
    }
    fun toggleLoop() {
        loopEnabled = !loopEnabled
        player?.isLooping = loopEnabled
    }
    fun stop() {
        generation++
        allowStart = false
        runCatching { player?.release() }
        if (noisyRegistered) {
            runCatching { appContext.unregisterReceiver(noisyReceiver) }
            noisyRegistered = false
        }
        audioManager.abandonAudioFocusRequest(focusRequest)
        player = null
        active = null
        playing = false
        loading = false
        error = false
        positionMs = 0
        durationMs = 0
        loopEnabled = false
    }
}
