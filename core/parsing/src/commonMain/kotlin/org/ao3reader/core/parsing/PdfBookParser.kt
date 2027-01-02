package org.ao3reader.core.parsing

import org.ao3reader.core.model.ParsedBook

expect object PdfBookParser : BookParser {
    override fun supports(fileName: String): Boolean
    override fun parse(fileName: String, bytes: ByteArray): ParsedBook
    fun parseFile(fileName: String, filePath: String, checkActive: () -> Unit = {}): ParsedBook
}
