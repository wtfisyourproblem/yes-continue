package org.ao3reader.ui.reader

internal object ReaderTranslationFront {
    fun sectionsForVisible(
        sections: List<TranslationSection>,
        visibleKeys: Set<String>,
    ): Set<Int> {
        if (visibleKeys.isEmpty() || sections.isEmpty()) return emptySet()
        val next = LinkedHashSet<Int>()
        sections.forEach { section ->
            if (section.items.any { it.key in visibleKeys }) next += section.index
        }
        return next
    }

    fun snapshot(
        available: Map<String, ParagraphTranslation>,
        sections: List<TranslationSection>,
        visibleSections: Set<Int>,
        retainedKeys: Set<String> = emptySet(),
    ): Map<String, ParagraphTranslation> {
        if (available.isEmpty()) return emptyMap()
        val keys = HashSet<String>(retainedKeys)
        sections.forEach { section ->
            if (section.index in visibleSections) keys += section.keys
        }
        if (keys.isEmpty()) return emptyMap()
        return available.filterKeys { it in keys }
    }
}
