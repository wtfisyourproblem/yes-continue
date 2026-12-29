package org.ao3reader.ui.reader

internal const val TAIL_SLACK_PX = 2f

/** 翻页模式：[page] 从 0 起，[count] 是本章总页数。 */
internal fun pageAtTail(page: Int, count: Int): Boolean =
    count > 0 && page >= count - 1

internal fun scrollAtTail(scrollY: Float, maxScroll: Int): Boolean =
    maxScroll <= 0 || scrollY >= maxScroll - TAIL_SLACK_PX

internal fun needsEndNotice(
    finishedAt: Long?,
    finishedTotal: Int?,
    finishedCompleted: Boolean?,
    completed: Boolean,
    total: Int,
): Boolean {
    if (finishedAt == null) return true
    if (completed) return finishedCompleted != true
    return finishedTotal != total
}
