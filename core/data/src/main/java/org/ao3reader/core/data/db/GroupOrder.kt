package org.ao3reader.core.data.db

data class GroupOrder(
    val id: Long,
    val order: Int,
    val pinned: Boolean,
    val pinnedChanged: Boolean = false,
)
