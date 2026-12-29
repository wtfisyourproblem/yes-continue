package org.ao3reader.ui.reader

import org.ao3reader.core.model.IndentPolicy
import org.ao3reader.core.model.LanguageRoute
import org.ao3reader.core.model.ReaderBlockAlign

internal data class ReaderLayoutRequest(
    val textIdentity: Long,
    val formattingIdentity: Long,
    val languageIdentity: Long,
    val widthPx: Int,
    val baseFontPx: Float,
    val typefaceKey: String,
    val lineHeightPx: Float,
    val lineSpacingMultiplier: Float,
    val indentPolicy: IndentPolicy,
    val preserveStyles: Boolean,
    val engineVersion: Int = LAYOUT_ROUTING_VERSION,
    val hyphenationVersion: Int = 0,
) {
    fun key(): String = buildString(192) {
        append(engineVersion).append('|').append(hyphenationVersion)
        append('|').append(textIdentity)
        append('|').append(formattingIdentity)
        append('|').append(languageIdentity)
        append('|').append(widthPx)
        append('|').append(baseFontPx)
        append('|').append(typefaceKey)
        append('|').append(lineHeightPx)
        append('|').append(lineSpacingMultiplier)
        append('|').append(indentPolicy.enabled)
        append('|').append(indentPolicy.paragraphFirstLineEm)
        append('|').append(indentPolicy.softBreakContinuationEm)
        append('|').append(indentPolicy.preformatted)
        append('|').append(preserveStyles)
    }
}

internal fun readerLayoutRequest(
    text: CharSequence,
    widthPx: Float,
    fontPx: Float,
    lineHeightPx: Float,
    lineSpacingMultiplier: Float,
    typefaceKey: String,
    indentPolicy: IndentPolicy,
    preserveStyles: Boolean,
    spans: List<LayoutSpan>,
    objects: List<LayoutObject>,
    blocks: List<LangBlock>,
): ReaderLayoutRequest {
    var textHash = 17L
    var index = 0
    while (index < text.length) {
        textHash = textHash * 31 + text[index].code
        index++
    }
    textHash = textHash * 31 + text.length
    var formatHash = 17L
    spans.forEach { span ->
        formatHash = formatHash * 31 + span.range.start
        formatHash = formatHash * 31 + span.range.end
        formatHash = formatHash * 31 + span.style.hashCode()
    }
    objects.forEach { obj ->
        formatHash = formatHash * 31 + obj.range.start
        formatHash = formatHash * 31 + obj.range.end
        formatHash = formatHash * 31 + obj.advance.toRawBits()
        formatHash = formatHash * 31 + obj.ascent.toRawBits()
        formatHash = formatHash * 31 + obj.descent.toRawBits()
    }
    var languageHash = 17L
    blocks.forEach { block ->
        languageHash = languageHash * 31 + block.start
        languageHash = languageHash * 31 + block.end
        languageHash = languageHash * 31 + block.softBreakOffsets.hashCode()
        languageHash = languageHash * 31 + if (block.continues) 1 else 0
        languageHash = languageHash * 31 + if (block.resumed) 1 else 0
        languageHash = languageHash * 31 + block.languageEvidence.ordinal
        languageHash = languageHash * 31 + block.route.ordinal
        languageHash = languageHash * 31 + (block.languageTag?.hashCode() ?: 0)
        languageHash = languageHash * 31 + block.paragraphId
        languageHash = languageHash * 31 + block.kind.ordinal
        languageHash = languageHash * 31 + block.alignment.storageId
        languageHash = languageHash * 31 + if (block.preformatted) 1 else 0
        languageHash = languageHash * 31 + if (block.indentFirstLine) 1 else 0
        // 正文字体身份决定字形与自然行高；字体切换后必须让缓存键失效并整章重排。
        languageHash = languageHash * 31 + block.bodyFont.storageId.hashCode()
    }
    return ReaderLayoutRequest(
        textIdentity = textHash,
        formattingIdentity = formatHash,
        languageIdentity = languageHash,
        widthPx = widthPx.toInt(),
        baseFontPx = fontPx,
        typefaceKey = typefaceKey,
        lineHeightPx = lineHeightPx,
        lineSpacingMultiplier = lineSpacingMultiplier,
        indentPolicy = indentPolicy,
        preserveStyles = preserveStyles,
    )
}

internal fun List<LangBlock>.routeSummary(): String =
    groupBy { it.route }.entries.joinToString(",") { (route, blocks) ->
        "${route.name}:${blocks.size}"
    }.ifEmpty { LanguageRoute.UNKNOWN.name + ":0" }

internal fun List<LangBlock>.alignmentSummary(): String =
    groupBy { it.alignment }.entries.joinToString(",") { (alignment, blocks) ->
        "${alignment.name}:${blocks.size}"
    }.ifEmpty { ReaderBlockAlign.DEFAULT.name + ":0" }
