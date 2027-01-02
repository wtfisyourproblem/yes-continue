package org.ao3reader.ui.common

data class UiNotice(
    val text: String,
    val actionLabel: String? = null,
    val long: Boolean = false,
    val needsNotificationPermission: Boolean = false,
    val onAction: (() -> Unit)? = null,
)
