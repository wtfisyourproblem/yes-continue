package org.ao3reader.ui.reader

import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.model.ParsedAudio

/** Owns the single audio stream for one reader session. */
expect class ReaderAudioController(context: PlatformContext) {
    val active: ParsedAudio?
    val playing: Boolean
    val loading: Boolean
    val error: Boolean
    val positionMs: Int
    val durationMs: Int
    val loopEnabled: Boolean

    fun toggle(audio: ParsedAudio)
    fun refresh()
    fun seek(fraction: Float)
    fun pause()
    fun toggleLoop()
    fun stop()
}
