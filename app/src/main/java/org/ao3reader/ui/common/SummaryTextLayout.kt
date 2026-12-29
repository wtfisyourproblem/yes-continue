package org.ao3reader.ui.common

import android.graphics.Canvas
import android.os.Build
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.LeadingMarginSpan
import org.ao3reader.core.model.LinkFormat
import java.util.Locale
import kotlin.math.roundToInt

/** 每段独立选择语言和断行规则，链接偏移以完整文本为准。 */
internal class SummaryTextLayout(
    text: String,
    basePaint: TextPaint,
    private val widthPx: Int,
    private val lineHeightPx: Float,
    maxLines: Int,
    paragraphGapPx: Float = 0f,
    firstLineIndentPx: Float = 0f,
    links: List<LinkFormat> = emptyList(),
    private val linkColor: Int = 0,
) {
    /** 一个自绘行：行号、单元边界（`[start, end)` 成对排列）、每个单元的起点 x 与所属链接。 */
    private class Run(
        val line: Int,
        val bounds: IntArray,
        val xs: FloatArray,
        val baseline: Float,
        /** 与单元一一对应：段内链接表的下标，-1 = 普通文字。 */
        val linkOf: IntArray,
    )

    /** 一段：一个 StaticLayout + 它在整块里的纵向偏移 + 需要本类自绘的内容。 */
    private class Block(
        val layout: StaticLayout,
        val paint: TextPaint,
        val top: Int,
        val visibleLines: Int,
        val runs: List<Run>,
        val truncatedLine: Int,
        val firstIndent: Int,
        /** 裁到本段内的链接（段内坐标）。 */
        val links: List<LinkFormat>,
    )

    private class LinkHit(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val link: LinkFormat,
    )

    private class Laid(
        val chinese: Boolean,
        val paint: TextPaint,
        val layout: StaticLayout,
        val blank: Boolean,
        val firstIndent: Int,
        /** 裁到本段内的链接（段内坐标）。 */
        val links: List<LinkFormat>,
    )

    var height: Int = 0
        private set

    private val blocks: List<Block>

    private val hits: List<LinkHit>

    init {
        val normalized = text.replace("\r\n", "\n")
        val segments = ArrayList<String>()
        val segmentStarts = ArrayList<Int>()
        var cursor = 0
        for (segment in normalized.split('\n')) {
            segments += segment
            segmentStarts += cursor
            cursor += segment.length + 1
        }
        val laid = ArrayList<Laid>(segments.size)
        val naturalLineHeight = HashMap<Boolean, Float>(2)
        for ((index, segment) in segments.withIndex()) {
            val blank = segment.isBlank()
            val body = if (segment.isEmpty()) " " else segment
            val chinese = !blank && looksChineseText(body)
            val localLinks =
                if (blank) emptyList() else clipLinks(links, segmentStarts[index], segment.length)
            val paint = TextPaint(basePaint).apply {
                textLocale = if (chinese) Locale.SIMPLIFIED_CHINESE else Locale.ENGLISH
            }
            val natural = naturalLineHeight.getOrPut(chinese) {
                val probe = StaticLayout.Builder
                    .obtain("M", 0, 1, paint, widthPx)
                    .setIncludePad(false)
                    .setLineSpacing(0f, 1f)
                    .also { it.disableFallbackLineSpacing() }
                    .build()
                (probe.getLineBottom(0) - probe.getLineTop(0)).toFloat().coerceAtLeast(1f)
            }
            val spacingAdd = (lineHeightPx - natural).coerceAtLeast(-natural * 0.3f)
            val firstIndent = if (blank) 0 else firstLineIndentPx.roundToInt()
            val body2: CharSequence = if (firstIndent > 0 || localLinks.isNotEmpty()) {
                SpannableString(body).apply {
                    if (firstIndent > 0) {
                        setSpan(
                            LeadingMarginSpan.Standard(firstIndent, 0),
                            0,
                            length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                    }
                    localLinks.forEach { link ->
                        setSpan(
                            LinkAppearanceSpan(linkColor),
                            link.start,
                            link.end,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                    }
                }
            } else {
                body
            }
            val builder = StaticLayout.Builder
                .obtain(body2, 0, body2.length, paint, widthPx)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(false)
                .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
                .setHyphenationFrequency(
                    if (chinese) {
                        Layout.HYPHENATION_FREQUENCY_NONE
                    } else {
                        Layout.HYPHENATION_FREQUENCY_FULL
                    },
                )
                .setJustificationMode(
                    if (chinese) {
                        Layout.JUSTIFICATION_MODE_NONE
                    } else {
                        Layout.JUSTIFICATION_MODE_INTER_WORD
                    },
                )
                .setLineSpacing(spacingAdd, 1f)
            builder.disableFallbackLineSpacing()
            laid += Laid(chinese, paint, builder.build(), blank, firstIndent, localLinks)
        }

        val totalLines = laid.sumOf { it.layout.lineCount }
        var truncateBlock = -1
        var truncateLine = -1
        if (maxLines != Int.MAX_VALUE && totalLines > maxLines.coerceAtLeast(0)) {
            var remaining = maxLines.coerceAtLeast(0)
            for ((index, item) in laid.withIndex()) {
                val count = item.layout.lineCount
                if (remaining <= count) {
                    truncateBlock = index
                    truncateLine = (remaining - 1).coerceAtLeast(0)
                    break
                }
                remaining -= count
            }
        }

        val out = ArrayList<Block>(laid.size)
        var y = 0f
        var skip = false
        var previousBlank = true
        for ((index, item) in laid.withIndex()) {
            if (!item.blank && !previousBlank) y += paragraphGapPx
            previousBlank = item.blank
            val lineCount = item.layout.lineCount
            val truncated = index == truncateBlock
            val visible = when {
                skip -> 0
                truncated -> truncateLine + 1
                else -> lineCount
            }
            if (visible <= 0) {
                skip = true
                out += Block(
                    item.layout,
                    item.paint,
                    y.roundToInt(),
                    0,
                    emptyList(),
                    -1,
                    item.firstIndent,
                    item.links,
                )
                continue
            }
            val runs = buildRuns(item, visible)
            val blockHeight = (visible * lineHeightPx).roundToInt()
            out += Block(
                layout = item.layout,
                paint = item.paint,
                top = y.roundToInt(),
                visibleLines = visible,
                runs = runs,
                truncatedLine = if (truncated) truncateLine else -1,
                firstIndent = item.firstIndent,
                links = item.links,
            )
            y += blockHeight
            if (truncated) skip = true
        }
        blocks = out
        height = y.roundToInt()

        val hitOut = ArrayList<LinkHit>()
        out.forEach { block -> hitOut += buildHits(block) }
        hits = hitOut
    }

    /** 把整份简介的链接裁到某一段内，并换算成段内偏移。 */
    private fun clipLinks(links: List<LinkFormat>, base: Int, length: Int): List<LinkFormat> {
        if (links.isEmpty() || length <= 0) return emptyList()
        val end = base + length
        val out = ArrayList<LinkFormat>(2)
        links.forEach { link ->
            val from = (maxOf(link.start, base) - base).coerceIn(0, length)
            val to = (minOf(link.end, end) - base).coerceIn(0, length)
            if (to > from) out += LinkFormat(from, to, link.target, link.kind)
        }
        return out
    }

    private fun buildRuns(laid: Laid, visibleLines: Int): List<Run> {
        if (!laid.chinese) return emptyList()
        if (visibleLines <= 1) return emptyList()
        val text = laid.layout.text
        val maxGap = laid.paint.textSize * MAX_GAP_EM
        val runs = ArrayList<Run>(visibleLines - 1)
        val lastJustified = minOf(visibleLines, laid.layout.lineCount) - 1
        for (line in 0 until lastJustified) {
            val start = laid.layout.getLineStart(line)
            var end = laid.layout.getLineEnd(line)
            while (end > start && text[end - 1].isWhitespace()) end--
            if (end - start < 2) continue
            val bounds = ArrayList<Int>(32)
            val linkOf = ArrayList<Int>(32)
            var i = start
            while (i < end) {
                val s = i
                if (isLatinRunChar(text[i])) {
                    i++
                    while (i < end && isLatinRunChar(text[i]) && !isLinkBoundary(laid.links, i)) i++
                } else {
                    i++
                }
                bounds += s
                bounds += i
                linkOf += linkIndexAt(laid.links, s)
            }
            val unitCount = bounds.size / 2
            if (unitCount < 2) continue
            val left = (if (line == 0) laid.firstIndent else 0).toFloat()
            val widths = FloatArray(unitCount)
            var used = 0f
            for (k in 0 until unitCount) {
                widths[k] = laid.paint.measureText(text, bounds[k * 2], bounds[k * 2 + 1])
                used += widths[k]
            }
            // 缩进段的首行起点在版心内侧，可用宽度必须扣掉 left（缩进量）。
            val available = laid.layout.width - left
            val extra = available - used
            if (extra <= 0.5f) continue
            val gap = extra / (unitCount - 1)
            if (gap > maxGap) continue
            val xs = FloatArray(unitCount)
            var x = left
            for (k in 0 until unitCount) {
                xs[k] = x
                x += widths[k] + gap
            }
            runs += Run(
                line = line,
                bounds = bounds.toIntArray(),
                xs = xs,
                baseline = laid.layout.getLineBaseline(line).toFloat(),
                linkOf = linkOf.toIntArray(),
            )
        }
        return runs
    }

    private fun buildHits(block: Block): List<LinkHit> {
        if (block.links.isEmpty() || block.visibleLines <= 0) return emptyList()
        val out = ArrayList<LinkHit>(block.links.size * 2)
        val runByLine = HashMap<Int, Run>(block.runs.size)
        block.runs.forEach { runByLine[it.line] = it }
        val layout = block.layout
        val text = layout.text
        for (line in 0 until block.visibleLines) {
            if (line == block.truncatedLine) continue
            val top = block.top + line * lineHeightPx
            val bottom = top + lineHeightPx
            val run = runByLine[line]
            if (run != null) {
                for (k in run.linkOf.indices) {
                    val index = run.linkOf[k]
                    if (index < 0) continue
                    val left = run.xs[k]
                    val right = left + block.paint.measureText(
                        text,
                        run.bounds[k * 2],
                        run.bounds[k * 2 + 1],
                    )
                    if (right > left) {
                        out += LinkHit(left, top, right, bottom, block.links[index])
                    }
                }
            } else {
                val lineStart = layout.getLineStart(line)
                val lineEnd = layout.getLineEnd(line)
                block.links.forEach { link ->
                    val from = maxOf(link.start, lineStart)
                    val to = minOf(link.end, lineEnd)
                    if (to <= from) return@forEach
                    val left = layout.getPrimaryHorizontal(from)
                    val right = layout.getPrimaryHorizontal(to)
                    if (right > left) out += LinkHit(left, top, right, bottom, link)
                }
            }
        }
        return out
    }

    fun linkAt(x: Float, y: Float): LinkFormat? {
        for (hit in hits) {
            if (x >= hit.left && x <= hit.right && y >= hit.top && y <= hit.bottom) return hit.link
        }
        return null
    }

    fun draw(canvas: Canvas) {
        if (height <= 0) return
        for (block in blocks) {
            if (block.visibleLines <= 0) continue
            val layout = block.layout
            canvas.save()
            canvas.translate(0f, block.top.toFloat())
            val needsClip = block.runs.isNotEmpty() ||
                block.truncatedLine >= 0 ||
                block.visibleLines < layout.lineCount
            if (needsClip) {
                canvas.save()
                for (run in block.runs) {
                    clipOutRun(canvas, layout, run)
                }
                if (block.truncatedLine >= 0) {
                    canvas.clipOutRect(
                        0f,
                        layout.getLineTop(block.truncatedLine).toFloat(),
                        layout.width.toFloat(),
                        layout.getLineBottom(block.truncatedLine).toFloat(),
                    )
                }
                if (block.visibleLines < layout.lineCount) {
                    canvas.clipOutRect(
                        0f,
                        layout.getLineTop(block.visibleLines).toFloat(),
                        layout.width.toFloat(),
                        layout.height.toFloat(),
                    )
                }
                layout.draw(canvas)
                canvas.restore()
            } else {
                layout.draw(canvas)
            }
            val text = layout.text
            val baseColor = block.paint.color
            for (run in block.runs) {
                var k = 0
                while (k < run.xs.size) {
                    // 链接与正文共用这支笔：链接单元换色 + 加下划线，画完必须还原， 否则后面的单元、以及下一次 draw 都会带着链接色。
                    if (run.linkOf[k] >= 0) {
                        block.paint.color = linkColor
                        block.paint.isUnderlineText = true
                    } else {
                        block.paint.color = baseColor
                        block.paint.isUnderlineText = false
                    }
                    canvas.drawText(
                        text,
                        run.bounds[k * 2],
                        run.bounds[k * 2 + 1],
                        run.xs[k],
                        run.baseline,
                        block.paint,
                    )
                    k++
                }
            }
            block.paint.color = baseColor
            block.paint.isUnderlineText = false
            if (block.truncatedLine >= 0) {
                drawTruncated(canvas, block)
            }
            canvas.restore()
        }
    }

    private fun clipOutRun(canvas: Canvas, layout: StaticLayout, run: Run) {
        canvas.clipOutRect(
            0f,
            layout.getLineTop(run.line).toFloat(),
            layout.width.toFloat(),
            layout.getLineBottom(run.line).toFloat(),
        )
    }

    private fun drawTruncated(canvas: Canvas, block: Block) {
        val layout = block.layout
        val line = block.truncatedLine
        val start = layout.getLineStart(line)
        var end = layout.getLineEnd(line)
        while (end > start && layout.text[end - 1].isWhitespace()) end--
        if (end <= start) return
        val left = (if (line == 0) block.firstIndent else 0).toFloat()
        val available = (layout.width - left).coerceAtLeast(1f)
        val source = TextUtils.concat(layout.text.subSequence(start, end), "\u2026")
        val ellipsized = TextUtils.ellipsize(
            source,
            block.paint,
            available,
            TextUtils.TruncateAt.END,
        )
        canvas.drawText(
            ellipsized,
            0,
            ellipsized.length,
            left,
            layout.getLineBaseline(line).toFloat(),
            block.paint,
        )
    }

    private companion object {
        const val MAX_GAP_EM = 0.5f

        /** 连续拉丁串的成员：字母、数字、行内连字符与撇号，必须整串作为一个单元。 */
        fun isLatinRunChar(ch: Char): Boolean {
            val code = ch.code
            return ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' ||
                ch == '\'' || ch == '-' || ch == '\u2019' ||
                code in 0x00C0..0x024F
        }

        fun isLinkBoundary(links: List<LinkFormat>, offset: Int): Boolean =
            links.any { it.start == offset || it.end == offset }

        /** [offset] 被哪条链接覆盖；-1 = 普通文字。段内链接通常只有个位数，线性扫比建索引划算。 */
        fun linkIndexAt(links: List<LinkFormat>, offset: Int): Int =
            links.indexOfFirst { offset >= it.start && offset < it.end }
    }
}

internal fun looksChineseText(text: CharSequence): Boolean {
    var cjk = 0
    var latin = 0
    for (ch in text) {
        when {
            ch in '\u4E00'..'\u9FFF' -> cjk++
            ch in '\u3400'..'\u4DBF' -> cjk++
            ch in '\uF900'..'\uFAFF' -> cjk++
            ch in '\u3040'..'\u30FF' -> cjk++
            ch in 'a'..'z' -> latin++
            ch in 'A'..'Z' -> latin++
        }
    }
    if (cjk == 0 && latin == 0) return false
    return cjk * 4 >= latin
}

private fun StaticLayout.Builder.disableFallbackLineSpacing() {
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            StaticLayout.Builder::class.java
                .getMethod("setUseLineSpacingFromFallbacks", Boolean::class.javaPrimitiveType)
                .invoke(this, false)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            StaticLayout.Builder::class.java
                .getMethod("setFallbackLineSpacing", Boolean::class.javaPrimitiveType)
                .invoke(this, false)
        }
    } catch (_: Throwable) {
    }
}
