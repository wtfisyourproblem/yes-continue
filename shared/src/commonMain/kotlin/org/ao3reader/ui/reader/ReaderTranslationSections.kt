package org.ao3reader.ui.reader

internal data class TranslationSection(
    val index: Int,
    val items: List<ReaderTranslationItem>,
    val sourceChars: Int,
    val sliceIndex: Int = 0,
) {
    val keys: Set<String> get() = items.mapTo(HashSet(items.size)) { it.key }
}

internal object TranslationSections {
    const val TARGET_CHARS = 3000

    const val MIN_CHARS = 500
    const val MAX_CHARS = 16000

    fun charCount(text: String): Int {
        var count = 0
        var i = 0
        while (i < text.length) {
            i += if (text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
            count++
        }
        return count
    }

    fun split(items: List<ReaderTranslationItem>, targetChars: Int): List<TranslationSection> {
        if (items.isEmpty()) return emptyList()
        val target = targetChars.coerceIn(MIN_CHARS, MAX_CHARS)
        val groups = ArrayList<List<ReaderTranslationItem>>()
        var current = ArrayList<ReaderTranslationItem>()
        var chars = 0
        items.forEach { item ->
            if (item.field != "paragraph") {
                if (current.isNotEmpty()) {
                    groups += current
                    current = ArrayList()
                    chars = 0
                }
                groups += listOf(item)
                return@forEach
            }
            val cost = charCount(item.text)
            if (current.isNotEmpty() && chars + cost > target && chars >= target / 2) {
                groups += current
                current = ArrayList()
                chars = 0
            }
            current += item
            chars += cost
        }
        if (current.isNotEmpty()) groups += current
        if (groups.size >= 2) {
            val previous = groups[groups.lastIndex - 1]
            val last = groups.last()
            val bothBody = last.all { it.field == "paragraph" } && previous.all { it.field == "paragraph" }
            if (bothBody) {
                val moved = ArrayList(last)
                val donor = ArrayList(previous)
                val half = target / 2
                while (moved.sumOf { charCount(it.text) } < half && donor.size > 1) {
                    moved.add(0, donor.removeAt(donor.lastIndex))
                }
                if (moved.size != last.size) {
                    groups[groups.lastIndex - 1] = donor
                    groups[groups.lastIndex] = moved
                }
            }
        }
        return groups.mapIndexed { index, group ->
            TranslationSection(index, group, group.sumOf { charCount(it.text) })
        }
    }
}
