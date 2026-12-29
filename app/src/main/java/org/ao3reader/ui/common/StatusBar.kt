package org.ao3reader.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class StatusBarSlot(val order: Int) {
    TRANSIENT(0),
    FAILURE(10),
    IMPORT(20),
    DOWNLOAD(30),
    BATCH(40),
}

data class StatusBarAction(
    val label: String,
    val onClick: () -> Unit,
)

data class StatusBarEntry(
    val id: String,
    val slot: StatusBarSlot,
    val text: String,
    val maxLines: Int = 1,
    val progress: Float? = null,
    val action: StatusBarAction? = null,
    /** null = 常驻；非 null 时到点自动收起。 */
    val timeoutMs: Long? = null,
    val closeDescription: String = "关闭提示",
    val onClosed: () -> Unit = {},
)

class StatusBarCenter(private val scope: CoroutineScope) {
    private val _entries = mutableStateListOf<StatusBarEntry>()
    val entries: List<StatusBarEntry> get() = _entries

    private val closedBySlot = mutableMapOf<StatusBarSlot, String>()
    private var transientJob: Job? = null

    fun transient(entry: StatusBarEntry) {
        require(entry.slot == StatusBarSlot.TRANSIENT) { "transient 只能用于 TRANSIENT 槽" }
        transientJob?.cancel()
        transientJob = null
        _entries.firstOrNull { it.slot == StatusBarSlot.TRANSIENT }?.let { previous ->
            _entries.remove(previous)
            previous.onClosed()
        }
        closedBySlot.remove(StatusBarSlot.TRANSIENT)
        _entries.add(entry)
        val timeout = entry.timeoutMs ?: return
        transientJob = scope.launch {
            delay(timeout)
            close(entry.id)
        }
    }

    /** 常驻条目：按槽位 upsert；同一 id 已被关闭则忽略。 */
    fun show(entry: StatusBarEntry) {
        if (closedBySlot[entry.slot] == entry.id) return
        val index = _entries.indexOfFirst { it.slot == entry.slot }
        if (index >= 0) {
            _entries[index] = entry
        } else {
            _entries.add(entry)
        }
    }

    fun remove(id: String) {
        val entry = _entries.firstOrNull { it.id == id } ?: return
        _entries.remove(entry)
        if (entry.slot == StatusBarSlot.TRANSIENT) {
            transientJob?.cancel()
            transientJob = null
        }
    }

    fun clear(slot: StatusBarSlot) {
        closedBySlot.remove(slot)
        val entry = _entries.firstOrNull { it.slot == slot } ?: return
        _entries.remove(entry)
        if (slot == StatusBarSlot.TRANSIENT) {
            transientJob?.cancel()
            transientJob = null
        }
    }

    fun close(id: String) {
        val entry = _entries.firstOrNull { it.id == id } ?: return
        _entries.remove(entry)
        closedBySlot[entry.slot] = entry.id
        if (entry.slot == StatusBarSlot.TRANSIENT) {
            transientJob?.cancel()
            transientJob = null
        }
        entry.onClosed()
    }
}

@Composable
fun StatusBarHost(
    center: StatusBarCenter,
    modifier: Modifier = Modifier,
    transientOnly: Boolean = false,
) {
    val entries = center.entries
        .filter { !transientOnly || it.slot == StatusBarSlot.TRANSIENT }
        .sortedBy { it.slot.order }
    if (entries.isEmpty()) return
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        entries.forEach { entry ->
            WineBanner(
                text = entry.text,
                onClose = { center.close(entry.id) },
                maxLines = entry.maxLines,
                progress = entry.progress,
                closeContentDescription = entry.closeDescription,
                action = entry.action?.let { action ->
                    {
                        TopTextAction(
                            label = action.label,
                            onClick = {
                                center.close(entry.id)
                                action.onClick()
                            },
                            trailing = true,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                },
            )
        }
    }
}

/** 状态条中心的组合局部；预览等无宿主场景为 null。 */
val LocalStatusBarCenter = staticCompositionLocalOf<StatusBarCenter?> { null }
