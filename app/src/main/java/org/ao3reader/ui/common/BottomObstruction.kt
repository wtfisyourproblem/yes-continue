package org.ao3reader.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf

enum class BottomObstructionLayer {
    FLIP_BAR,
    SELECTION_BAR,
    PAGE_FOOTER,
}

@Stable
class BottomObstructionRegistry {
    private data class Entry(val layer: BottomObstructionLayer, val heightPx: Int)

    private val entries = mutableStateMapOf<Any, Entry>()

    val totalHeightPx: Int
        get() = BottomObstructionLayer.entries.sumOf { layer ->
            entries.values.asSequence()
                .filter { it.layer == layer }
                .maxOfOrNull { it.heightPx }
                ?: 0
        }

    fun update(owner: Any, layer: BottomObstructionLayer, heightPx: Int) {
        val normalized = heightPx.coerceAtLeast(0)
        if (normalized == 0) {
            entries.remove(owner)
            return
        }
        val next = Entry(layer, normalized)
        if (entries[owner] != next) entries[owner] = next
    }

    fun unregister(owner: Any) {
        entries.remove(owner)
    }
}

val LocalBottomObstructionRegistry = staticCompositionLocalOf<BottomObstructionRegistry?> { null }

@Composable
fun ReportBottomObstruction(
    layer: BottomObstructionLayer,
    heightPx: Int,
    active: Boolean = true,
) {
    val registry = LocalBottomObstructionRegistry.current
    val owner = remember { Any() }
    DisposableEffect(registry, owner) {
        onDispose { registry?.unregister(owner) }
    }
    SideEffect { registry?.update(owner, layer, if (active) heightPx else 0) }
}
