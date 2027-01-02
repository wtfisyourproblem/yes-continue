package org.ao3reader.core.model

object SummaryLinksCodec {
    fun encode(links: List<LinkFormat>): String =
        if (links.isEmpty()) "" else ChapterFormatCodec.encode(
            formats = emptyList(),
            summaryLinks = listOf(links),
        )

    fun decode(value: String): List<LinkFormat> {
        if (value.isEmpty()) return emptyList()
        return ChapterFormatCodec.decodePresentation(value).summaryLinks.firstOrNull().orEmpty()
    }
}
