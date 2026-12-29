package org.ao3reader.ui.reader

import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.LinkTargets

internal sealed interface LinkOpen {
    data class InBook(val chapterIndex: Int, val fragment: String?) : LinkOpen
    /** 交给系统浏览器前先征得用户确认。 */
    data class External(val url: String) : LinkOpen
    data class Unavailable(val reason: String) : LinkOpen
}

internal object ReaderLinks {
    private val AO3_CHAPTER = Regex("^/works/(\\d+)(?:/chapters/(\\d+))?/?$")

    /** 本地作品的 workRemoteId 为 null，链接按外部地址处理。 */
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
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase().orEmpty()
        if (!org.ao3reader.core.model.Ao3Hosts.isKnownAo3Host(host)) return null
        val match = AO3_CHAPTER.find(uri.path.orEmpty()) ?: return null
        if (match.groupValues[1] != workRemoteId) return null
        val chapterId = match.groupValues[2].takeIf { it.isNotEmpty() }
            ?: return LinkOpen.InBook(0, uri.fragment)
        val index = chapters.indexOfFirst { it.remoteChapterId == chapterId }
        return if (index >= 0) LinkOpen.InBook(index, uri.fragment) else null
    }

    fun hostOf(url: String): String =
        runCatching { java.net.URI(url).host }.getOrNull()?.removePrefix("www.")?.takeIf { it.isNotBlank() }
            ?: url.take(48)
}
