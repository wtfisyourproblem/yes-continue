package org.ao3reader.ui.reader

/** 正文图片在整章文本中占用的左闭右开区间。 */
internal class ImageSlot(val start: Int, val end: Int, val span: ImageBlockSpan)

/** 从按起点升序排列、互不重叠的图片区间中查找当前绘制偏移。 */
internal fun imageSlotAt(slots: List<ImageSlot>, offset: Int): ImageSlot? {
    var lo = 0
    var hi = slots.size - 1
    var found: ImageSlot? = null
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val slot = slots[mid]
        when {
            offset < slot.start -> hi = mid - 1
            else -> {
                found = slot
                lo = mid + 1
            }
        }
    }
    val slot = found ?: return null
    return if (offset < slot.end) slot else null
}
