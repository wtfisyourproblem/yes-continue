package org.ao3reader.core.parsing

import org.ao3reader.core.model.InlineFormat
import org.ao3reader.core.model.LinkFormat

internal data class PdfLine(
    val page: Int,
    val x: Float,
    val y: Float,
    val right: Float,
    val size: Float,
    val text: String,
    val styles: List<InlineFormat> = emptyList(),
    val jpeg: ByteArray? = null,
    val sectionTitle: Boolean = false,
    val imageExt: String = "jpg",
    val links: List<LinkFormat> = emptyList(),
)
