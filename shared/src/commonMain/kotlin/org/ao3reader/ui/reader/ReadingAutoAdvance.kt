package org.ao3reader.ui.reader

enum class AutoPageTranslationState {
    DISABLED,
    WAITING,
    LAYOUT_PENDING,
    READY,
    FAILED,
}

internal fun autoPageTranslationState(
    translationEnabled: Boolean,
    translationFailed: Boolean,
    sectionPending: Boolean,
    hasCommittedTranslation: Boolean,
    layoutReady: Boolean,
): AutoPageTranslationState = when {
    translationFailed -> AutoPageTranslationState.FAILED
    !translationEnabled -> AutoPageTranslationState.DISABLED
    sectionPending -> AutoPageTranslationState.WAITING
    hasCommittedTranslation && !layoutReady -> AutoPageTranslationState.LAYOUT_PENDING
    hasCommittedTranslation -> AutoPageTranslationState.READY
    else -> AutoPageTranslationState.READY
}
