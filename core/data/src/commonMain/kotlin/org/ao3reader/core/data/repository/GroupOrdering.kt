package org.ao3reader.core.data.repository

import org.ao3reader.core.data.db.GroupOrder

/** 拖到首位时置顶，其余位置按分组边界确定 pinned。 */
fun planGroupOrder(
    currentPinned: Map<Long, Boolean>,
    orderedIds: List<Long>,
    movedId: Long,
): List<GroupOrder> {
    val movedIndex = orderedIds.indexOf(movedId)
    if (movedIndex < 0) return emptyList()

    val pinnedCount = orderedIds.count { it != movedId && currentPinned[it] == true }
    val wasPinned = currentPinned[movedId] == true
    val movedPinned = when {
        movedIndex == 0 -> true
        wasPinned -> movedIndex <= pinnedCount
        else -> movedIndex < pinnedCount
    }

    var pinnedOrder = 0
    var normalOrder = 0
    return orderedIds.map { id ->
        val pinned = if (id == movedId) movedPinned else currentPinned[id] == true
        GroupOrder(
            id = id,
            order = if (pinned) pinnedOrder++ else normalOrder++,
            pinned = pinned,
            pinnedChanged = pinned != (currentPinned[id] == true),
        )
    }
}
