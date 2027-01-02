package org.ao3reader.ui.reader

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

internal class ReaderUiStore(initial: ReaderUiState) {
    private val mutable = MutableStateFlow(initial)

    val state: StateFlow<ReaderUiState> = mutable

    val current: ReaderUiState get() = mutable.value

    fun update(block: (ReaderUiState) -> ReaderUiState) {
        mutable.update(block)
    }
}
