package org.ao3reader.ui.reader

import org.ao3reader.core.model.AutoPageSpeed

enum class AutoPageTranslationState {
    DISABLED,

    WAITING,

    LAYOUT_PENDING,

    READY,

    /** 翻译失败（含排版失败）：暂停并提示，等用户重试或关掉翻译。 */
    FAILED,
}

internal fun autoPageTranslationState(
    translationEnabled: Boolean,
    translationFailed: Boolean,
    sectionPending: Boolean,
    hasCommittedTranslation: Boolean,
    layoutReady: Boolean,
): AutoPageTranslationState = when {
    // 顺序有意义：失败会把 translationEnabled 关掉，必须先于 DISABLED 判断。
    translationFailed -> AutoPageTranslationState.FAILED
    !translationEnabled -> AutoPageTranslationState.DISABLED
    sectionPending -> AutoPageTranslationState.WAITING
    hasCommittedTranslation && !layoutReady -> AutoPageTranslationState.LAYOUT_PENDING
    hasCommittedTranslation -> AutoPageTranslationState.READY
    else -> AutoPageTranslationState.READY
}

internal fun canAutoPageTurnNow(
    attached: Boolean,
    windowVisible: Boolean,
    layoutApplied: Boolean,
    layoutPending: Boolean,
    layoutFailed: Boolean,
    hasPages: Boolean,
    selectionActive: Boolean,
    gestureActive: Boolean,
    turnIdle: Boolean,
): Boolean = attached && windowVisible && layoutApplied && !layoutPending && !layoutFailed &&
    hasPages && !selectionActive && !gestureActive && turnIdle

internal class ReadingAutoAdvanceTimer(
    private val post: (delayMs: Long, action: Runnable) -> Unit,
    private val remove: (action: Runnable) -> Unit,
    private val onDue: () -> Unit,
) {
    var enabled: Boolean = false
        private set

    var intervalMs: Long = AutoPageSpeed.DEFAULT.seconds * 1_000L
        private set

    var armed: Boolean = false
        private set

    private val tick = Runnable {
        armed = false
        if (enabled) onDue()
    }

    fun update(enabled: Boolean, intervalMs: Long): Boolean {
        val interval = intervalMs.coerceAtLeast(MIN_INTERVAL_MS)
        if (enabled == this.enabled && interval == this.intervalMs) return false
        this.enabled = enabled
        this.intervalMs = interval
        if (enabled) arm() else cancel()
        return true
    }

    fun arm() {
        if (!enabled) {
            cancel()
            return
        }
        remove(tick)
        armed = true
        post(intervalMs, tick)
    }

    fun cancel() {
        remove(tick)
        armed = false
    }

    companion object {
        const val MIN_INTERVAL_MS = 5_000L
    }
}
