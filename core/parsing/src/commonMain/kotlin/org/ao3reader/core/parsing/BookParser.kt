package org.ao3reader.core.parsing

import org.ao3reader.core.model.ParsedBook

interface BookParser {
    fun supports(fileName: String): Boolean
    fun parse(fileName: String, bytes: ByteArray): ParsedBook
}

class UnsupportedBookFormat(fileName: String) : IllegalArgumentException(
    "不支持的文件格式：${fileName.substringAfterLast('.', "unknown").uppercase()}。目前只支持 EPUB、MOBI、PDF 与 HTML 文件。"
)

object BookParserRegistry {
    private val parsers: List<BookParser> = listOf(EpubBookParser(), MobiBookParser(), HtmlBookParser(), PdfBookParser)

    fun isSupported(fileName: String): Boolean = parsers.any { it.supports(fileName) }

    fun parse(fileName: String, bytes: ByteArray): ParsedBook {
        require(bytes.isNotEmpty()) { "文件为空，无法导入。" }
        val parser = parsers.firstOrNull { it.supports(fileName) }
            ?: throw UnsupportedBookFormat(fileName)
        return parser.parse(fileName, bytes)
    }

    fun supportedExtensions(): Set<String> = setOf("epub", "mobi", "html", "htm", "pdf")
}
