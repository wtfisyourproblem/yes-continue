@file:OptIn(ExperimentalForeignApi::class)

package org.ao3reader.ui.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.cinterop.ExperimentalForeignApi
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.model.ParsedAudio
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.AVFAudio.AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation
import platform.AVFAudio.setActive
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.duration
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.rate
import platform.AVFoundation.seekToTime
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.darwin.NSObjectProtocol

actual class ReaderAudioController actual constructor(context: PlatformContext) {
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

    private var player: AVPlayer? = null
    private var generation = 0
    private var sourceIndex = 0
    private var allowStart = false
    private val observers = mutableListOf<NSObjectProtocol>()

    actual fun toggle(audio: ParsedAudio) {
        if (_active == audio && player != null) {
            val current = player ?: return
            if (_loading) {
                allowStart = !allowStart
                if (allowStart) {
                    activateAudioSession()
                    current.play()
                    _playing = true
                } else {
                    current.pause()
                    _playing = false
                }
                return
            }
            if (current.rate > 0f) {
                pause()
            } else {
                allowStart = true
                activateAudioSession()
                current.play()
                _playing = true
                _loading = false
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
        val nsUrl = NSURL.URLWithString(source.url) ?: run {
            prepareNext(token)
            return
        }
        _loading = true
        _error = false
        activateAudioSession()
        val item = AVPlayerItem.playerItemWithURL(nsUrl)
        val next = AVPlayer(playerItem = item)
        player = next
        attachObservers(token, item, next)
        if (allowStart) {
            next.play()
            _playing = true
        }
        refresh()
    }

    private fun activateAudioSession() {
        runCatching {
            val session = AVAudioSession.sharedInstance()
            session.setCategory(AVAudioSessionCategoryPlayback, error = null)
            session.setActive(true, error = null)
        }
    }

    private fun attachObservers(token: Int, item: AVPlayerItem, avPlayer: AVPlayer) {
        clearObservers()
        val center = NSNotificationCenter.defaultCenter
        observers += center.addObserverForName(
            name = AVPlayerItemDidPlayToEndTimeNotification,
            `object` = item,
            queue = NSOperationQueue.mainQueue,
        ) { _ ->
            if (token != generation || player !== avPlayer) return@addObserverForName
            if (_loopEnabled) {
                avPlayer.seekToTime(CMTimeMakeWithSeconds(0.0, preferredTimescale = 600))
                avPlayer.play()
                _playing = true
                _positionMs = 0
            } else {
                allowStart = false
                _playing = false
                _positionMs = 0
            }
        }
        observers += center.addObserverForName(
            name = AVPlayerItemFailedToPlayToEndTimeNotification,
            `object` = item,
            queue = NSOperationQueue.mainQueue,
        ) { _ ->
            if (token == generation && player === avPlayer) {
                avPlayer.pause()
                player = null
                prepareNext(token)
            }
        }
        observers += center.addObserverForName(
            name = AVAudioSessionInterruptionNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { note ->
            val type = (note?.userInfo?.get(AVAudioSessionInterruptionTypeKey) as? NSNumber)?.unsignedLongValue
            if (type == AVAudioSessionInterruptionTypeBegan) pause()
        }
        observers += center.addObserverForName(
            name = AVAudioSessionRouteChangeNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { note ->
            val reason = (note?.userInfo?.get(AVAudioSessionRouteChangeReasonKey) as? NSNumber)?.unsignedLongValue
            if (reason == AVAudioSessionRouteChangeReasonOldDeviceUnavailable) pause()
        }
    }

    private fun clearObservers() {
        val center = NSNotificationCenter.defaultCenter
        observers.forEach { center.removeObserver(it) }
        observers.clear()
    }

    actual fun refresh() {
        val current = player ?: return
        val item = current.currentItem ?: return
        if (item.status == AVPlayerItemStatusFailed) {
            val token = generation
            current.pause()
            player = null
            prepareNext(token)
            return
        }
        if (item.status == AVPlayerItemStatusReadyToPlay) {
            _loading = false
            val durSec = CMTimeGetSeconds(item.duration)
            if (!durSec.isNaN() && !durSec.isInfinite() && durSec > 0.0) {
                _durationMs = (durSec * 1000.0).toInt()
            }
            _playing = current.rate > 0f || allowStart
        } else {
            // While AVPlayerItem is still buffering/resolving (status == Unknown), preserve intent so
            // polling continues until ReadyToPlay or Failed.
            _playing = allowStart
        }
        val curSec = CMTimeGetSeconds(current.currentTime())
        if (!curSec.isNaN() && !curSec.isInfinite() && curSec >= 0.0) {
            _positionMs = (curSec * 1000.0).toInt()
        }
    }

    actual fun seek(fraction: Float) {
        val dur = _durationMs
        val current = player ?: return
        if (dur > 0) {
            val targetSec = (dur * fraction.coerceIn(0f, 1f)) / 1000.0
            current.seekToTime(CMTimeMakeWithSeconds(targetSec, preferredTimescale = 600))
        }
        refresh()
    }

    actual fun pause() {
        allowStart = false
        player?.pause()
        _playing = false
    }

    actual fun toggleLoop() {
        _loopEnabled = !_loopEnabled
    }

    actual fun stop() {
        generation++
        allowStart = false
        clearObservers()
        player?.pause()
        player = null
        runCatching {
            AVAudioSession.sharedInstance().setActive(
                false,
                withOptions = AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation,
                error = null,
            )
        }
        _active = null
        _playing = false
        _loading = false
        _error = false
        _positionMs = 0
        _durationMs = 0
        _loopEnabled = false
    }
}
