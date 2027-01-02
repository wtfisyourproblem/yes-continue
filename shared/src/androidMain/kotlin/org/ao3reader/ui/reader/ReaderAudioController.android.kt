package org.ao3reader.ui.reader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.model.ParsedAudio

actual class ReaderAudioController actual constructor(context: PlatformContext) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
        )
        .setOnAudioFocusChangeListener { change ->
            if (change != AudioManager.AUDIOFOCUS_GAIN) pause()
        }.build()
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            pause()
        }
    }
    private var noisyRegistered = false

    private var _active by mutableStateOf<ParsedAudio?>(null)
    actual val active: ParsedAudio? get() = _active
    private var _playing by mutableStateOf(false)
    actual val playing: Boolean get() = _playing
    private var _loading by mutableStateOf(false)
    actual val loading: Boolean get() = _loading
    private var _error by mutableStateOf(false)
    actual val error: Boolean get() = _error
    private var _positionMs by mutableStateOf(0)
    actual val positionMs: Int get() = _positionMs
    private var _durationMs by mutableStateOf(0)
    actual val durationMs: Int get() = _durationMs
    private var _loopEnabled by mutableStateOf(false)
    actual val loopEnabled: Boolean get() = _loopEnabled

    private var player: MediaPlayer? = null
    private var generation = 0
    private var sourceIndex = 0
    private var allowStart = false

    actual fun toggle(audio: ParsedAudio) {
        if (_active == audio && player != null) {
            if (_loading) {
                allowStart = !allowStart
                return
            }
            val current = player ?: return
            if (runCatching { current.isPlaying }.getOrDefault(false)) pause() else {
                allowStart = true
                startPrepared(current)
            }
            return
        }
        stop()
        _active = audio
        allowStart = true
        _loopEnabled = audio.loop
        sourceIndex = 0
        prepareNext(generation)
    }

    private fun prepareNext(token: Int) {
        val audio = _active ?: return
        _playing = false
        _positionMs = 0
        _durationMs = 0
        val source = audio.sources.getOrNull(sourceIndex++) ?: run {
            _loading = false
            _error = true
            return
        }
        _loading = true
        _error = false
        val next = MediaPlayer()
        player = next
        runCatching {
            next.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            )
            next.setDataSource(source.url)
            next.isLooping = _loopEnabled
            next.setOnPreparedListener {
                if (token != generation || player !== it) return@setOnPreparedListener
                _loading = false
                _durationMs = runCatching { it.duration }.getOrDefault(0)
                if (allowStart) startPrepared(it)
            }
            next.setOnCompletionListener {
                if (token == generation && player === it) {
                    _playing = false
                    _positionMs = 0
                }
            }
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

    actual fun refresh() {
        _positionMs = runCatching { player?.currentPosition ?: 0 }.getOrDefault(0)
    }

    actual fun seek(fraction: Float) {
        val duration = _durationMs
        if (duration > 0) runCatching { player?.seekTo((duration * fraction.coerceIn(0f, 1f)).toInt()) }
        refresh()
    }

    actual fun pause() {
        allowStart = false
        runCatching { player?.pause() }
        _playing = false
    }

    private fun startPrepared(current: MediaPlayer) {
        _error = runCatching { start(current) }.isFailure
    }

    private fun start(current: MediaPlayer) {
        check(audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        if (!noisyRegistered) {
            appContext.registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            noisyRegistered = true
        }
        current.start()
        _playing = true
    }

    actual fun toggleLoop() {
        _loopEnabled = !_loopEnabled
        player?.isLooping = _loopEnabled
    }

    actual fun stop() {
        generation++
        allowStart = false
        runCatching { player?.release() }
        if (noisyRegistered) {
            runCatching { appContext.unregisterReceiver(noisyReceiver) }
            noisyRegistered = false
        }
        audioManager.abandonAudioFocusRequest(focusRequest)
        player = null
        _active = null
        _playing = false
        _loading = false
        _error = false
        _positionMs = 0
        _durationMs = 0
        _loopEnabled = false
    }
}
