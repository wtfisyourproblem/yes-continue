package org.ao3reader.core.parsing

import org.ao3reader.core.model.ParsedBook
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.Locale

class HtmlBookParser : BookParser {

    override fun supports(fileName: String): Boolean =
        fileName.substringAfterLast('.', "").lowercase(Locale.ROOT) in EXTENSIONS

    override fun parse(fileName: String, bytes: ByteArray): ParsedBook {
        require(bytes.size <= MAX_FILE_BYTES) { "文件超过 128 MB。" }
        val decoded = HtmlCharsetDetector.detect(bytes)
        val html = decoded.text
        require(html.isNotBlank()) { "文件为空，无法导入。" }
        return parseHtml(html, fileName)
    }

    internal fun parseHtml(html: String, fileName: String): ParsedBook {
        val doc = Jsoup.parse(html)
        return parseDocument(doc, fileName)
    }

    private fun parseDocument(doc: Document, fileName: String): ParsedBook {
        if (isAo3Document(doc)) {
            val baseUrl = extractChapterSourceUrl(doc) ?: "https://archiveofourown.org/works/"
            return Ao3HtmlWorkParser.parseDocument(doc, fileName, baseUrl = baseUrl)
        }
        if (ForumThreadParser.detect(doc) != null) {
            return ForumThreadParser.parse(doc, fileName).book
        }
        return GenericHtmlBookParser.parse(doc, fileName)
    }

    private fun isAo3Document(doc: Document): Boolean {
        val chapters = doc.selectFirst("#chapters")
        val userstuff = doc.select(".userstuff")
        val tags = doc.selectFirst("dl.tags")
        val byline = doc.selectFirst(".byline")
        val meta = doc.selectFirst(".meta")
        val tocHeading = doc.selectFirst("h2.toc-heading, h2.heading")
        val worksLink = doc.select("a[href]").any { anchor ->
            val href = anchor.attr("href")
            href.contains("archiveofourown.org/works/", ignoreCase = true) ||
                href.matches(Regex("""(?i).*/works/\d+.*""")) && byline != null
        } || doc.selectFirst("link[rel=canonical]")?.attr("href")
            ?.contains("/works/", ignoreCase = true) == true

        val strong = (chapters != null && userstuff.isNotEmpty()) ||
            (tags != null && byline != null && userstuff.isNotEmpty() && tocHeading != null) ||
            (worksLink && userstuff.isNotEmpty() && (tags != null || chapters != null))
        val structured = chapters != null && (byline != null || tags != null || worksLink) &&
            (userstuff.isNotEmpty() || tocHeading != null)
        val metaStructured = meta != null && tags != null && byline != null && chapters != null
        return strong || structured || metaStructured
    }

    companion object {
        private val EXTENSIONS = setOf("html", "htm")
        private const val MAX_FILE_BYTES = 128 * 1024 * 1024
    }
}
