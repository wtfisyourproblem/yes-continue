package org.ao3reader.ui.reader

import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.LinkTargets

internal sealed interface LinkOpen {
    data class InBook(val chapterIndex: Int, val fragment: String?) : LinkOpen
    data class External(val url: String) : LinkOpen
    data class Unavailable(val reason: String) : LinkOpen
}

internal object ReaderLinks {
    private val AO3_CHAPTER = Regex("^/works/(\\d+)(?:/chapters/(\\d+))?/?$")

    fun plan(target: String, kind: LinkKind, chapters: List<Chapter>, workRemoteId: String?): LinkOpen =
        when (kind) {
            LinkKind.BOOK -> {
                val book = LinkTargets.parseBook(target)
                when {
                    book == null -> LinkOpen.Unavailable("书内链接目标无效")
                    book.chapterIndex !in chapters.indices -> LinkOpen.Unavailable("书内链接目标不存在")
                    else -> LinkOpen.InBook(book.chapterIndex, book.fragment)
                }
            }
            LinkKind.EXTERNAL -> {
                val url = LinkTargets.external(target)
                if (url == null) LinkOpen.Unavailable("不支持的链接")
                else ao3Internal(url, chapters, workRemoteId) ?: LinkOpen.External(url)
            }
        }

    private fun ao3Internal(url: String, chapters: List<Chapter>, workRemoteId: String?): LinkOpen.InBook? {
        if (workRemoteId.isNullOrBlank()) return null
        val (host, path, fragment) = parseUrlParts(url) ?: return null
        if (!org.ao3reader.core.model.Ao3Hosts.isKnownAo3Host(host.lowercase())) return null
        val match = AO3_CHAPTER.find(path) ?: return null
        if (match.groupValues[1] != workRemoteId) return null
        val chapterId = match.groupValues[2].takeIf { it.isNotEmpty() }
            ?: return LinkOpen.InBook(0, fragment)
        val index = chapters.indexOfFirst { it.remoteChapterId == chapterId }
        return if (index >= 0) LinkOpen.InBook(index, fragment) else null
    }

    fun hostOf(url: String): String =
        parseUrlParts(url)?.first?.removePrefix("www.")?.takeIf { it.isNotBlank() }
            ?: url.take(48)

    private fun parseUrlParts(url: String): Triple<String, String, String?>? {
        val schemeIdx = url.indexOf("://")
        if (schemeIdx < 0) return null
        val rest = url.substring(schemeIdx + 3)
        val fragment = rest.substringAfter('#', "").takeIf { '#' in rest }
        val withoutFrag = rest.substringBefore('#')
        val withoutQuery = withoutFrag.substringBefore('?')
        val slashIdx = withoutQuery.indexOf('/')
        val authority = if (slashIdx >= 0) withoutQuery.substring(0, slashIdx) else withoutQuery
        val path = if (slashIdx >= 0) withoutQuery.substring(slashIdx) else ""
        val host = authority.substringAfterLast('@').substringBefore(':').trim()
        if (host.isEmpty()) return null
        return Triple(host, path, fragment)
    }
}
