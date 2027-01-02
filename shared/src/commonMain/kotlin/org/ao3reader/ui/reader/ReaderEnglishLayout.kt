package org.ao3reader.ui.reader

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.model.EnglishLinePlanner
import org.ao3reader.core.model.EnglishLinePlanner.Kind
import org.ao3reader.core.model.LinkFormat
import org.ao3reader.core.model.ParagraphFormat
import org.ao3reader.core.model.ReaderBlockAlign
import org.ao3reader.core.model.ReaderBodyFont
import org.ao3reader.core.model.charCountUtf16
import org.ao3reader.core.model.codePointAtUtf16
import org.ao3reader.core.model.isIdeographicCodePoint
import org.ao3reader.platform.PlatformFontKey
import org.ao3reader.platform.PlatformFontMetrics
import org.ao3reader.platform.PlatformHyphenMetrics
import org.ao3reader.platform.PlatformTextBounds
import org.ao3reader.platform.graphemeClusterBoundaries
import org.ao3reader.platform.lineBreakBoundaries
import org.ao3reader.platform.platformFontMetrics
import org.ao3reader.platform.platformHyphenMetrics
import org.ao3reader.platform.platformRunAdvance
import org.ao3reader.platform.platformSpaceWidth
import org.ao3reader.platform.platformTextBounds
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Common line-level text layout interface shared by:
 *  - [SkiaTextBlockLayout] (headings, preformatted, fallback blocks),
 *  - [PlannedEnglishBlockLayout] (exact Android `EnglishLayoutEngine` + `EnglishLinePlanner`),
 *  - [PlannedMixedBlockLayout] (exact Android `MixedLineBreaker` + `MultilingualBreaks`).
 *
 * Every coordinate returned is in block-local pixels.
 */
internal interface ReaderBlockLayout {
    val lineCount: Int
    val heightPx: Float
    val textLength: Int

    fun getLineTop(line: Int): Float
    fun getLineBottom(line: Int): Float
    fun getLineBaseline(line: Int): Float
    fun getLineStart(line: Int): Int
    fun getLineEnd(line: Int): Int
    fun getLineLeft(line: Int): Float
    fun getLineRight(line: Int): Float
    fun getLineForOffset(offset: Int): Int
    fun getHorizontalPosition(offset: Int): Float
    fun getBoundingBox(offset: Int): Rect
    fun getOffsetForPosition(pos: Offset): Int
    fun isRtlAt(offset: Int): Boolean = false
    fun getUnderlineDescentPx(): Float
    val lineDescent: Float get() = getUnderlineDescentPx()

    /**
     * Visual horizontal `[left..right]` runs on [line] covering `[from, to)`.
     * Returns multiple disjoint visual runs on RTL/Bidi lines (matching Android `StaticTextLayout.bidiRanges`).
     */
    fun highlightHorizontalRanges(line: Int, from: Int, to: Int): List<ClosedFloatingPointRange<Float>> {
        val lineStart = getLineStart(line)
        val lineEnd = getLineEnd(line)
        val segStart = max(from, lineStart)
        val segEnd = min(to, lineEnd)
        if (segEnd <= segStart) return emptyList()
        val left = if (segStart == lineStart) getLineLeft(line) else getHorizontalPosition(segStart)
        val right = if (segEnd >= lineEnd) getLineRight(line) else getHorizontalPosition(segEnd)
        val l = min(left, right)
        val r = max(left, right)
        return if (r > l) listOf(l..r) else emptyList()
    }

    /**
     * Draws lines `[startLine..endLine]` (inclusive) into [drawScope].
     *
     * [baseColor] overrides only the block's default/baked base text color at draw time
     * (link colors and explicit inline author colors are preserved); [Color.Unspecified]
     * keeps the color baked into the layout. Stroke width comes from [strokePx] so changing
     * `settings.ink` never requires re-layout or re-pagination.
     */
    fun draw(
        drawScope: DrawScope,
        startLine: Int,
        endLine: Int,
        strokePx: Float,
        baseColor: Color = Color.Unspecified,
    )
}

/**
 * Standard Skia/Compose TextLayoutResult adapter implementing [ReaderBlockLayout]
 * with RTL/Bidi visual range splitting (matching Android `StaticTextLayout.bidiRanges`).
 */
internal class SkiaTextBlockLayout(
    val result: TextLayoutResult,
    private val textMeasurer: TextMeasurer? = null,
) : ReaderBlockLayout {
    // Re-measured layout for draw-time base color overrides. Kept separate from [result] so the
    // cached `TextMeasurer` entry is never mutated via Paragraph.paint color overrides (which
    // would trigger a full paragraph rebuild on annotated text and bleed across slices).
    private var recoloredCache: Pair<Color, TextLayoutResult>? = null

    private fun resultFor(baseColor: Color): TextLayoutResult {
        val current = result.layoutInput.style.color
        if (baseColor == Color.Unspecified || baseColor == current) return result
        val measurer = textMeasurer ?: return result
        recoloredCache?.let { if (it.first == baseColor) return it.second }
        val remeasured = runCatching {
            measurer.measure(
                text = result.layoutInput.text,
                style = result.layoutInput.style.copy(color = baseColor),
                constraints = result.layoutInput.constraints,
            )
        }.getOrNull() ?: return result
        recoloredCache = baseColor to remeasured
        return remeasured
    }
    override val lineCount: Int get() = result.lineCount
    override val heightPx: Float get() = result.size.height.toFloat()
    override val textLength: Int get() = result.layoutInput.text.length

    private val hasRtl: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        val s = result.layoutInput.text.text
        s.any { ch ->
            val c = ch.code
            c in 0x0590..0x08FF || c in 0xFB1D..0xFEFF
        }
    }

    override fun getLineTop(line: Int): Float = result.getLineTop(line)
    override fun getLineBottom(line: Int): Float = result.getLineBottom(line)
    override fun getLineBaseline(line: Int): Float = result.getLineBaseline(line)
    override fun getLineStart(line: Int): Int = result.getLineStart(line)
    override fun getLineEnd(line: Int): Int = result.getLineEnd(line)
    override fun getLineLeft(line: Int): Float = result.getLineLeft(line)
    override fun getLineRight(line: Int): Float = result.getLineRight(line)
    override fun getLineForOffset(offset: Int): Int =
        result.getLineForOffset(offset.coerceIn(0, result.layoutInput.text.length))

    override fun getHorizontalPosition(offset: Int): Float =
        result.getHorizontalPosition(offset.coerceIn(0, result.layoutInput.text.length), usePrimaryDirection = true)

    override fun getBoundingBox(offset: Int): Rect =
        result.getBoundingBox(offset.coerceIn(0, (result.layoutInput.text.length - 1).coerceAtLeast(0)))

    override fun getOffsetForPosition(pos: Offset): Int = result.getOffsetForPosition(pos)

    override fun isRtlAt(offset: Int): Boolean {
        if (textLength <= 0) return false
        return result.getBidiRunDirection(offset.coerceIn(0, textLength - 1)) == ResolvedTextDirection.Rtl
    }

    override fun getUnderlineDescentPx(): Float {
        if (result.lineCount <= 0) return 4f
        val d = result.getLineBottom(0) - result.getLineBaseline(0)
        return d.coerceIn(2f, 16f)
    }

    override fun highlightHorizontalRanges(line: Int, from: Int, to: Int): List<ClosedFloatingPointRange<Float>> {
        if (!hasRtl) return super.highlightHorizontalRanges(line, from, to)
        val lineStart = getLineStart(line)
        val lineEnd = getLineEnd(line)
        val segStart = max(from, lineStart)
        val segEnd = min(to, lineEnd)
        if (segEnd <= segStart) return emptyList()
        val boxes = ArrayList<ClosedFloatingPointRange<Float>>(segEnd - segStart)
        for (o in segStart until segEnd) {
            val box = result.getBoundingBox(o)
            val l = min(box.left, box.right)
            val r = max(box.left, box.right)
            if (r > l) boxes += l..r
        }
        if (boxes.isEmpty()) return emptyList()
        boxes.sortBy { it.start }
        val merged = ArrayList<ClosedFloatingPointRange<Float>>(boxes.size)
        var curL = boxes[0].start
        var curR = boxes[0].endInclusive
        for (i in 1 until boxes.size) {
            val b = boxes[i]
            if (b.start <= curR + 1.5f) {
                curR = max(curR, b.endInclusive)
            } else {
                merged += curL..curR
                curL = b.start
                curR = b.endInclusive
            }
        }
        merged += curL..curR
        return merged
    }

    override fun draw(
        drawScope: DrawScope,
        startLine: Int,
        endLine: Int,
        strokePx: Float,
        baseColor: Color,
    ) {
        val effective = resultFor(baseColor)
        if (strokePx > 0f) {
            drawScope.drawText(
                textLayoutResult = effective,
                textDecoration = TextDecoration.None,
                drawStyle = Stroke(width = strokePx, join = StrokeJoin.Round),
            )
        }
        drawScope.drawText(textLayoutResult = effective)
        drawInlineImageStubs(drawScope, effective.layoutInput.text.text, this, startLine, endLine)
    }
}

private val STUB_FILL_COLOR = Color(0xFFEEEEEE)
private val STUB_STROKE_COLOR = Color(0xFFD2D2D2)

private fun drawInlineImageStubs(
    drawScope: DrawScope,
    text: String,
    layout: ReaderBlockLayout,
    startLine: Int,
    endLine: Int,
) {
    if ('\uFFFC' !in text || layout.lineCount <= 0) return
    val lo = startLine.coerceIn(0, layout.lineCount - 1)
    val hi = endLine.coerceIn(lo, layout.lineCount - 1)
    val fromChar = layout.getLineStart(lo).coerceIn(0, text.length)
    val toChar = layout.getLineEnd(hi).coerceIn(fromChar, text.length)
    val radius = CornerRadius(3f, 3f)
    val stroke = Stroke(width = 1f)
    for (i in fromChar until toChar) {
        if (text[i] != '\uFFFC') continue
        val box = layout.getBoundingBox(i)
        if (box.width <= 0f || box.height <= 0f) continue
        val topLeft = Offset(box.left, box.top)
        val sz = Size(box.width, box.height)
        drawScope.drawRoundRect(color = STUB_FILL_COLOR, topLeft = topLeft, size = sz, cornerRadius = radius)
        drawScope.drawRoundRect(
            color = STUB_STROKE_COLOR,
            topLeft = Offset(box.left + 0.5f, box.top + 0.5f),
            size = Size((box.width - 1f).coerceAtLeast(1f), (box.height - 1f).coerceAtLeast(1f)),
            cornerRadius = radius,
            style = stroke,
        )
    }
}

/**
 * Virtual soft-break continuation indent adapter matching Android's `LegacyIndentAdapter` +
 * `IndentedReaderLayout`: maps original source offsets <-> display offsets when `\u3000\u3000`
 * continuation indents are injected after eligible `\n` breaks on Skia-fallback paragraphs.
 */
internal class IndentedSkiaBlockLayout(
    private val sourceLength: Int,
    private val delegate: SkiaTextBlockLayout,
    private val srcToDisp: IntArray,
    private val dispToSrc: IntArray,
) : ReaderBlockLayout {
    override val lineCount: Int get() = delegate.lineCount
    override val heightPx: Float get() = delegate.heightPx
    override val textLength: Int get() = sourceLength

    private fun toDisp(src: Int): Int = srcToDisp[src.coerceIn(0, sourceLength)]
    private fun toSrc(disp: Int): Int = dispToSrc[disp.coerceIn(0, dispToSrc.lastIndex)]

    override fun getLineTop(line: Int): Float = delegate.getLineTop(line)
    override fun getLineBottom(line: Int): Float = delegate.getLineBottom(line)
    override fun getLineBaseline(line: Int): Float = delegate.getLineBaseline(line)
    override fun getLineStart(line: Int): Int = toSrc(delegate.getLineStart(line))
    override fun getLineEnd(line: Int): Int = toSrc(delegate.getLineEnd(line))
    override fun getLineLeft(line: Int): Float = delegate.getLineLeft(line)
    override fun getLineRight(line: Int): Float = delegate.getLineRight(line)
    override fun getLineForOffset(offset: Int): Int = delegate.getLineForOffset(toDisp(offset))
    override fun getHorizontalPosition(offset: Int): Float = delegate.getHorizontalPosition(toDisp(offset))
    override fun getBoundingBox(offset: Int): Rect = delegate.getBoundingBox(toDisp(offset))
    override fun getOffsetForPosition(pos: Offset): Int = toSrc(delegate.getOffsetForPosition(pos))
    override fun isRtlAt(offset: Int): Boolean = delegate.isRtlAt(toDisp(offset))
    override fun getUnderlineDescentPx(): Float = delegate.getUnderlineDescentPx()

    override fun highlightHorizontalRanges(line: Int, from: Int, to: Int): List<ClosedFloatingPointRange<Float>> =
        delegate.highlightHorizontalRanges(line, toDisp(from), toDisp(to))

    override fun draw(
        drawScope: DrawScope,
        startLine: Int,
        endLine: Int,
        strokePx: Float,
        baseColor: Color,
    ) = delegate.draw(drawScope, startLine, endLine, strokePx, baseColor)
}

/**
 * Shared Android `shouldIndentAfterSoftBreak` rule (matches `ReaderFormatting.kt`):
 * a single `\n` followed by a non-whitespace character indents the continuation line.
 */
internal fun shouldIndentAfterSoftBreak(text: CharSequence, offset: Int): Boolean =
    offset > 0 && offset + 1 < text.length && text[offset] == '\n' &&
        text[offset - 1] != '\n' && !text[offset + 1].isWhitespace() && text[offset + 1] != '\uFFFC'

/**
 * Android `readableSourceColor` contrast guard: preserves an author-specified inline color
 * only when its contrast against the reader's surface meets WCAG AA (4.5:1); otherwise falls back.
 */
internal fun readableSourceColor(argb: Int?, fallback: Color, surfaceColor: Color = Color.White): Color {
    val raw = argb ?: return fallback
    val candidate = Color(raw)
    fun channel(v: Float): Double =
        if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    val l1 = 0.2126 * channel(candidate.red) + 0.7152 * channel(candidate.green) + 0.0722 * channel(candidate.blue)
    val l2 = 0.2126 * channel(surfaceColor.red) + 0.7152 * channel(surfaceColor.green) + 0.0722 * channel(surfaceColor.blue)
    val hi = max(l1, l2)
    val lo = min(l1, l2)
    val contrast = (hi + 0.05) / (lo + 0.05)
    return if (contrast >= 4.5) candidate else fallback
}

internal fun Char.isHanIdeograph(): Boolean = isIdeographicCodePoint(code)

internal fun containsHan(text: CharSequence): Boolean {
    var i = 0
    while (i < text.length) {
        val cp = codePointAtUtf16(text, i)
        if (isIdeographicCodePoint(cp)) return true
        i += charCountUtf16(cp)
    }
    return false
}

/**
 * Splits [text] at hard `\n` boundaries into `(start, end)` segments (excluding the `\n` itself),
 * matching Android `EnglishTokenizer.splitSegments`.
 */
internal data class TextSegment(val start: Int, val end: Int)

internal fun splitTextSegments(text: String): List<TextSegment> {
    val out = ArrayList<TextSegment>()
    var start = 0
    for (i in text.indices) {
        if (text[i] == '\n') {
            out += TextSegment(start, i)
            start = i + 1
        }
    }
    out += TextSegment(start, text.length)
    if (out.size > 1 && text.endsWith('\n') && out.last().let { it.start == it.end }) {
        out.removeAt(out.lastIndex)
    }
    return out
}

/**
 * Per-character style array honoring `InlineFormat` (`bold`, `italic`, `scale`, `color`) and `links`,
 * using the block's single resolved `fontFamily` (matching Android `LangBlock.bodyFont` — no per-char
 * CJK/Latin family splitting inside a paragraph).
 */
internal fun buildPerCharStyleMap(
    text: String,
    baseStyle: TextStyle,
    format: ParagraphFormat?,
    links: List<LinkFormat>,
    linkColor: Color,
    surfaceColor: Color = Color.White,
): Array<TextStyle> {
    val len = text.length
    val baseNoAlign = baseStyle.copy(textAlign = TextAlign.Start, textIndent = TextIndent.None)
    val baseSizeSp = baseNoAlign.fontSize.value
    if (format?.runs.isNullOrEmpty() && links.isEmpty()) {
        return Array(len) { baseNoAlign }
    }

    val bold = BooleanArray(len)
    val italic = BooleanArray(len)
    val scale = FloatArray(len) { 1f }
    val explicitColor = arrayOfNulls<Color>(len)
    val isLink = BooleanArray(len)

    format?.runs?.forEach { r ->
        val s = r.start.coerceIn(0, len)
        val e = r.end.coerceIn(s, len)
        val resolvedScale = r.scale.coerceIn(0.5f, 3f)
        val resolvedColor = r.color?.let { readableSourceColor(it, baseNoAlign.color, surfaceColor) }
            ?.takeIf { it != baseNoAlign.color }
        for (i in s until e) {
            if (r.bold) bold[i] = true
            if (r.italic) italic[i] = true
            if (resolvedScale != 1f) scale[i] = resolvedScale
            if (resolvedColor != null) explicitColor[i] = resolvedColor
        }
    }
    links.forEach { l ->
        val s = l.start.coerceIn(0, len)
        val e = l.end.coerceIn(s, len)
        for (i in s until e) isLink[i] = true
    }

    data class StyleKey(
        val b: Boolean,
        val it: Boolean,
        val link: Boolean,
        val scBits: Int,
        val col: Long,
    )

    val cache = HashMap<StyleKey, TextStyle>(16)
    return Array(len) { i ->
        val sc = scale[i]
        val col = if (isLink[i]) linkColor else (explicitColor[i] ?: baseNoAlign.color)
        val key = StyleKey(bold[i], italic[i], isLink[i], sc.toRawBits(), col.value.toLong())
        cache.getOrPut(key) {
            baseNoAlign.copy(
                fontSize = if (sc != 1f) (baseSizeSp * sc).sp else baseNoAlign.fontSize,
                fontWeight = if (bold[i]) FontWeight.Bold else baseNoAlign.fontWeight,
                fontStyle = if (italic[i]) FontStyle.Italic else baseNoAlign.fontStyle,
                color = col,
                textDecoration = if (isLink[i]) TextDecoration.Underline else baseNoAlign.textDecoration,
            )
        }
    }
}

/**
 * Per-character [PlatformFontKey] matching Android `EnglishTextMeasurer.styles` 1:1.
 */
internal fun buildPerCharFontKeys(
    text: String,
    bodyFont: ReaderBodyFont,
    baseFontPx: Float,
    baseBold: Boolean,
    baseItalic: Boolean,
    format: ParagraphFormat?,
    languageTag: String?,
): Array<PlatformFontKey> {
    val len = text.length
    val baseKey = PlatformFontKey(bodyFont, baseFontPx, baseBold, baseItalic, languageTag)
    if (format?.runs.isNullOrEmpty()) {
        return Array(len) { baseKey }
    }
    val bold = BooleanArray(len) { baseBold }
    val italic = BooleanArray(len) { baseItalic }
    val scale = FloatArray(len) { 1f }
    format?.runs?.forEach { r ->
        val s = r.start.coerceIn(0, len)
        val e = r.end.coerceIn(s, len)
        val sc = r.scale.coerceIn(0.5f, 3f)
        for (i in s until e) {
            if (r.bold) bold[i] = true
            if (r.italic) italic[i] = true
            if (sc != 1f) scale[i] = sc
        }
    }
    val cache = HashMap<PlatformFontKey, PlatformFontKey>(8)
    return Array(len) { i ->
        val k = PlatformFontKey(bodyFont, baseFontPx * scale[i], bold[i], italic[i], languageTag)
        cache.getOrPut(k) { k }
    }
}

/**
 * Platform-backed measurement cache combining:
 *  - real [PlatformFontMeter] metrics (HarfBuzz `Shaper` advance, real glyph ink bounds, font metrics)
 *    matching Android `TextPaint` / `EnglishTextMeasurer`, and
 *  - Compose [TextMeasurer] strictly for constructing renderable `TextLayoutResult` runs during placement.
 */
internal class WordMeasureCache(
    private val measurer: TextMeasurer,
    private val platformContext: PlatformContext? = null,
    private val maxEntries: Int = 32768,
    private val maxLayoutEntries: Int = 8192,
    @kotlin.concurrent.Volatile
    private var onCheckCancelled: () -> Unit = {},
) {
    private data class LayoutKey(val text: String, val style: TextStyle)
    private data class AdvanceKey(val text: String, val font: PlatformFontKey)

    private val layouts = HashMap<LayoutKey, TextLayoutResult>(1024)
    private val advances = HashMap<AdvanceKey, Float>(1024)
    private val fontMetricsCache = HashMap<PlatformFontKey, PlatformFontMetrics>(16)
    private val spaceCache = HashMap<PlatformFontKey, Float>(16)
    private val hyphenCache = HashMap<PlatformFontKey, PlatformHyphenMetrics>(16)
    private val boundsCache = HashMap<AdvanceKey, PlatformTextBounds>(256)
    private var workCounter = 0

    // Lets long single-paragraph layout loops abort promptly on a background dispatcher.
    private fun tick() {
        if (++workCounter and 0x3F == 0) onCheckCancelled()
    }

    /** Clears the layout coroutine's cancellation hook once measurement finishes so draw-time lookups never throw. */
    fun detachCancellation() {
        onCheckCancelled = {}
    }

    fun fontMetrics(key: PlatformFontKey): PlatformFontMetrics =
        fontMetricsCache.getOrPut(key) { platformFontMetrics(platformContext, key) }

    fun naturalLineHeight(font: ReaderBodyFont, fontPx: Float): Float =
        fontMetrics(PlatformFontKey(font, fontPx, bold = false, italic = false)).naturalHeight

    fun spaceWidth(key: PlatformFontKey): Float =
        spaceCache.getOrPut(key) { platformSpaceWidth(platformContext, key) }

    fun hyphenMetrics(key: PlatformFontKey): PlatformHyphenMetrics =
        hyphenCache.getOrPut(key) { platformHyphenMetrics(platformContext, key) }

    fun advance(
        text: String,
        start: Int,
        end: Int,
        ctxStart: Int,
        ctxEnd: Int,
        key: PlatformFontKey,
    ): Float {
        tick()
        if (start >= end) return 0f
        if (end - start == 1 && text[start] == ' ') return spaceWidth(key)
        if (ctxStart == start && ctxEnd == end) {
            val sub = text.substring(start, end)
            val ak = AdvanceKey(sub, key)
            advances[ak]?.let { return it }
            if (advances.size >= maxEntries) advances.clear()
            return platformRunAdvance(platformContext, key, text, start, end, ctxStart, ctxEnd, end)
                .also { advances[ak] = it }
        }
        return platformRunAdvance(platformContext, key, text, start, end, ctxStart, ctxEnd, end)
    }

    fun fragmentAdvance(
        text: String,
        start: Int,
        end: Int,
        offset: Int,
        key: PlatformFontKey,
    ): Float {
        tick()
        return platformRunAdvance(platformContext, key, text, start, end, start, end, offset)
    }

    fun textBounds(
        text: String,
        start: Int,
        end: Int,
        key: PlatformFontKey,
    ): PlatformTextBounds {
        tick()
        if (start >= end) return PlatformTextBounds(0f, 0f, 0f, 0f, isEmpty = true)
        val sub = text.substring(start, end)
        val bk = AdvanceKey(sub, key)
        boundsCache[bk]?.let { return it }
        if (boundsCache.size >= maxEntries) boundsCache.clear()
        return platformTextBounds(platformContext, key, text, start, end).also { boundsCache[bk] = it }
    }

    /** Creates a renderable [TextLayoutResult] strictly for drawing placed runs. */
    fun measure(text: String, style: TextStyle): TextLayoutResult {
        tick()
        return measureCached(text, style)
    }

    /** Draw-time variant of [measure] that shares the layout cache without invoking coroutine cancellation checks. */
    fun measureForDraw(text: String, style: TextStyle): TextLayoutResult =
        measureCached(text, style)

    private fun measureCached(text: String, style: TextStyle): TextLayoutResult {
        val k = LayoutKey(text, style)
        layouts[k]?.let { return it }
        if (layouts.size >= maxLayoutEntries) layouts.clear()
        val res = measurer.measure(
            text = text,
            style = style,
            maxLines = 1,
            softWrap = false,
            constraints = Constraints(maxWidth = Constraints.Infinity),
        )
        layouts[k] = res
        return res
    }

    fun naturalLineHeight(sample: String, style: TextStyle): Float {
        val clean = style.copy(
            lineHeight = TextUnit.Unspecified,
            textAlign = TextAlign.Start,
            textIndent = TextIndent.None,
        )
        return measure(sample, clean).size.height.toFloat().coerceAtLeast(1f)
    }
}

internal data class PositionedRun(
    val start: Int,
    val end: Int,
    val x: Float,
    val advance: Float,
    val layout: TextLayoutResult,
    val scaleX: Float = 1f,
    val syntheticBold: Boolean = false,
    val syntheticItalic: Boolean = false,
    val fontSizePx: Float = 0f,
    val leadingTrim: Float = 0f,
)

internal data class PlannedTextLine(
    val start: Int,
    val visibleEnd: Int,
    val top: Float,
    val bottom: Float,
    val baseline: Float,
    val contentLeft: Float,
    val visualRight: Float,
    val runs: List<PositionedRun>,
    val hyphenX: Float = 0f,
    val hyphenLayout: TextLayoutResult? = null,
)

/**
 * Shared [ReaderBlockLayout] implementation backed by pre-positioned [PlannedTextLine]s.
 * Draws every run aligned to the exact integer Android baseline (`line.baseline - run.layout.getLineBaseline(0)`).
 */
internal open class PositionedLinesBlockLayout(
    protected val text: String,
    protected val lines: List<PlannedTextLine>,
    private val underlineDescentPx: Float,
    private val wordCache: WordMeasureCache? = null,
    private val bakedBaseColor: Color = Color.Unspecified,
    private val linkColor: Color = Color.Unspecified,
) : ReaderBlockLayout {
    override val lineCount: Int get() = lines.size
    override val heightPx: Float get() = lines.lastOrNull()?.bottom ?: 0f
    override val textLength: Int get() = text.length

    override fun getLineTop(line: Int): Float = lines[line.coerceIn(0, lines.lastIndex)].top
    override fun getLineBottom(line: Int): Float = lines[line.coerceIn(0, lines.lastIndex)].bottom
    override fun getLineBaseline(line: Int): Float = lines[line.coerceIn(0, lines.lastIndex)].baseline
    override fun getLineStart(line: Int): Int = lines[line.coerceIn(0, lines.lastIndex)].start
    override fun getLineEnd(line: Int): Int = lines[line.coerceIn(0, lines.lastIndex)].visibleEnd
    override fun getLineLeft(line: Int): Float = lines[line.coerceIn(0, lines.lastIndex)].contentLeft
    override fun getLineRight(line: Int): Float = lines[line.coerceIn(0, lines.lastIndex)].visualRight
    override fun getUnderlineDescentPx(): Float = underlineDescentPx

    override fun getLineForOffset(offset: Int): Int {
        if (lines.isEmpty()) return 0
        val o = offset.coerceIn(0, text.length)
        for (i in lines.indices) {
            val l = lines[i]
            val nextStart = lines.getOrNull(i + 1)?.start ?: (text.length + 1)
            if (o < nextStart || i == lines.lastIndex) return i
            if (o < l.visibleEnd) return i
        }
        return lines.lastIndex
    }

    override fun getHorizontalPosition(offset: Int): Float {
        if (lines.isEmpty()) return 0f
        val o = offset.coerceIn(0, text.length)
        val line = lines[getLineForOffset(o)]
        if (o <= line.start) return line.contentLeft
        if (o >= line.visibleEnd) return line.visualRight
        for (run in line.runs) {
            val slotLeft = run.x + run.leadingTrim
            val slotWidth = (run.advance - run.leadingTrim).coerceAtLeast(0f)
            if (o < run.start) return slotLeft
            if (o == run.end) return slotLeft + slotWidth
            if (o in run.start until run.end) {
                val local = o - run.start
                return run.x + run.scaleX * run.layout.getHorizontalPosition(local, usePrimaryDirection = true)
            }
        }
        return line.visualRight
    }

    override fun getBoundingBox(offset: Int): Rect {
        if (lines.isEmpty()) return Rect.Zero
        val o = offset.coerceIn(0, (text.length - 1).coerceAtLeast(0))
        val line = lines[getLineForOffset(o)]
        for (run in line.runs) {
            if (o in run.start until run.end) {
                val local = (o - run.start).coerceIn(0, (run.layout.layoutInput.text.length - 1).coerceAtLeast(0))
                val box = run.layout.getBoundingBox(local)
                return Rect(
                    left = run.x + run.scaleX * box.left,
                    top = line.top,
                    right = run.x + run.scaleX * box.right,
                    bottom = line.bottom,
                )
            }
        }
        val x0 = getHorizontalPosition(o)
        val x1 = getHorizontalPosition((o + 1).coerceAtMost(text.length))
        return Rect(min(x0, x1), line.top, max(x0, x1).coerceAtLeast(x0 + 2f), line.bottom)
    }

    override fun getOffsetForPosition(pos: Offset): Int {
        if (lines.isEmpty()) return 0
        var lineIdx = lines.lastIndex
        for (i in lines.indices) {
            if (pos.y < lines[i].bottom) {
                lineIdx = i
                break
            }
        }
        val line = lines[lineIdx]
        if (line.runs.isEmpty() || pos.x <= line.contentLeft) return line.start
        if (pos.x >= line.visualRight) return line.visibleEnd.coerceAtLeast(line.start)
        for (i in line.runs.indices) {
            val run = line.runs[i]
            val slotLeft = run.x + run.leadingTrim
            val slotRight = run.x + run.advance
            if (pos.x < slotLeft) {
                val prev = line.runs.getOrNull(i - 1) ?: return run.start
                val prevRight = prev.x + prev.advance
                return if (pos.x - prevRight < slotLeft - pos.x) prev.end else run.start
            }
            if (pos.x <= slotRight) {
                val local = run.layout.getOffsetForPosition(Offset((pos.x - run.x) / run.scaleX, 0f))
                    .coerceIn(0, run.end - run.start)
                return (run.start + local).coerceIn(line.start, line.visibleEnd)
            }
        }
        return line.visibleEnd
    }

    /**
     * Runs are split by [StyleKey] (including color and link state), so each run's `TextLayoutResult`
     * has a single uniform color. A run follows the block's base color iff its measured color equals
     * [bakedBaseColor] and is not the link color; explicit author inline colors never equal
     * [bakedBaseColor] by construction in `buildPerCharStyleMap`.
     */
    private fun baseColorOverrideFor(measuredColor: Color, baseColor: Color): Color? =
        if (baseColor != Color.Unspecified &&
            measuredColor != linkColor &&
            measuredColor == bakedBaseColor &&
            measuredColor != baseColor
        ) baseColor else null

    private fun recoloredLayout(layout: TextLayoutResult, targetColor: Color?): TextLayoutResult {
        if (targetColor == null) return layout
        val cache = wordCache ?: return layout
        val style = layout.layoutInput.style
        if (style.color == targetColor) return layout
        return cache.measureForDraw(text = layout.layoutInput.text.text, style = style.copy(color = targetColor))
    }

    private fun DrawScope.drawRun(
        run: PositionedRun,
        topLeft: Offset,
        baselineY: Float,
        stroke: Stroke?,
        overrideColor: Color?,
    ) {
        val effectiveStroke = when {
            run.syntheticBold -> Stroke(
                width = max(stroke?.width ?: 0f, (run.fontSizePx.takeIf { it > 0f } ?: 16f) * 0.024f),
                join = StrokeJoin.Round,
            )
            else -> stroke
        }
        val drawLayout = recoloredLayout(run.layout, overrideColor)
        fun emit() {
            if (effectiveStroke != null) {
                drawText(
                    textLayoutResult = drawLayout,
                    topLeft = topLeft,
                    textDecoration = TextDecoration.None,
                    drawStyle = effectiveStroke,
                )
            }
            drawText(textLayoutResult = drawLayout, topLeft = topLeft)
        }
        if (run.syntheticItalic) {
            val skew = Matrix().apply {
                values[Matrix.SkewX] = -0.25f
            }
            withTransform({
                translate(left = topLeft.x, top = baselineY)
                transform(skew)
                translate(left = -topLeft.x, top = -baselineY)
            }) { emit() }
        } else {
            emit()
        }
    }

    override fun draw(
        drawScope: DrawScope,
        startLine: Int,
        endLine: Int,
        strokePx: Float,
        baseColor: Color,
    ) {
        if (lines.isEmpty()) return
        val lo = startLine.coerceIn(0, lines.lastIndex)
        val hi = endLine.coerceIn(lo, lines.lastIndex)
        val strokeStyle = if (strokePx > 0f) Stroke(width = strokePx, join = StrokeJoin.Round) else null
        for (i in lo..hi) {
            val line = lines[i]
            for (run in line.runs) {
                val runBase = if (run.layout.lineCount > 0) run.layout.getLineBaseline(0) else 0f
                val topLeft = Offset(run.x, line.baseline - runBase)
                val overrideColor = baseColorOverrideFor(run.layout.layoutInput.style.color, baseColor)
                if (run.scaleX == 1f) {
                    drawScope.drawRun(run, topLeft, line.baseline, strokeStyle, overrideColor)
                } else {
                    drawScope.scale(scaleX = run.scaleX, scaleY = 1f, pivot = topLeft) {
                        drawRun(run, topLeft, line.baseline, strokeStyle, overrideColor)
                    }
                }
            }
            val hyphen = line.hyphenLayout
            if (hyphen != null) {
                val hBase = if (hyphen.lineCount > 0) hyphen.getLineBaseline(0) else 0f
                val topLeft = Offset(line.hyphenX, line.baseline - hBase)
                val hDraw = recoloredLayout(hyphen, baseColorOverrideFor(hyphen.layoutInput.style.color, baseColor))
                if (strokeStyle != null) {
                    drawScope.drawText(
                        textLayoutResult = hDraw,
                        topLeft = topLeft,
                        textDecoration = TextDecoration.None,
                        drawStyle = strokeStyle,
                    )
                }
                drawScope.drawText(
                    textLayoutResult = hDraw,
                    topLeft = topLeft,
                )
            }
        }
        drawInlineImageStubs(drawScope, text, this, lo, hi)
    }
}

/**
 * Exact KMP port of Android's `EnglishTokenizer` + `EnglishLayoutEngine` + `HyphenMetrics`:
 *  - Uses BOTH `graphemeClusterBoundaries` AND `lineBreakBoundaries` (matching `BreakIterator`).
 *  - Uses real HarfBuzz `Shaper` run advances, font metrics, and hyphen ink bounds via [PlatformFontMeter].
 *  - Supports ALL 5 alignments (`DEFAULT`, `JUSTIFY`, `LEFT` via [EnglishLinePlanner];
 *    `CENTER` and `RIGHT` via greedy `pickLine` + `autoHyphenSplit` + `emergencySplit`).
 *  - Computes exact integer line top/bottom/baseline matching Android `EnglishLine`.
 */
internal class PlannedEnglishBlockLayout private constructor(
    text: String,
    lines: List<PlannedTextLine>,
    underlineDescentPx: Float,
    wordCache: WordMeasureCache? = null,
    bakedBaseColor: Color = Color.Unspecified,
    linkColor: Color = Color.Unspecified,
) : PositionedLinesBlockLayout(text, lines, underlineDescentPx, wordCache, bakedBaseColor, linkColor) {

    private enum class AtomKind { Word, Space, Tab, NoBreakSpace, SoftHyphen, Object }

    private class TokenAtom(
        val start: Int,
        val end: Int,
        val kind: AtomKind,
        val width: Float,
        val breakAfter: Boolean,
        val graphemes: IntArray,
        val autoHyphen: Boolean = false,
    )

    companion object {
        private const val WIDTH_EPSILON = 0.5f

        fun buildOrNull(
            text: String,
            baseStyle: TextStyle,
            bodyFont: ReaderBodyFont,
            blockKind: BlockKind,
            alignment: ReaderBlockAlign,
            format: ParagraphFormat?,
            links: List<LinkFormat>,
            linkColor: Color,
            surfaceColor: Color,
            contentWidthPx: Float,
            firstLineIndentPx: Float,
            softBreakIndentPx: Float,
            fontSizePx: Float,
            lineHeightPx: Float,
            cache: WordMeasureCache,
            platformContext: PlatformContext?,
            hyphenLanguage: String?,
            languageTag: String?,
            continues: Boolean = false,
            lineHeightMultiplier: Float = 0f,
        ): PlannedEnglishBlockLayout? {
            if (text.isBlank() || contentWidthPx <= 0f) return null
            if (!alignment.isEnglishBodySupported()) return null
            // Abort early on RTL characters (matches Android EnglishCapability.check).
            for (ch in text) {
                val c = ch.code
                if (c in 0x0590..0x08FF || c in 0xFB1D..0xFEFF || c in 0x2066..0x2069) return null
            }

            val cleanBase = baseStyle.copy(
                lineHeight = TextUnit.Unspecified,
                textAlign = TextAlign.Start,
                textIndent = TextIndent.None,
            )
            val styleAtChar = buildPerCharStyleMap(
                text = text,
                baseStyle = cleanBase,
                format = format,
                links = links,
                linkColor = linkColor,
                surfaceColor = surfaceColor,
            )
            val fontKeys = buildPerCharFontKeys(
                text = text,
                bodyFont = bodyFont,
                baseFontPx = fontSizePx,
                baseBold = cleanBase.fontWeight == FontWeight.Bold,
                baseItalic = cleanBase.fontStyle == FontStyle.Italic,
                format = format,
                languageTag = languageTag,
            )
            val baseFontKey = PlatformFontKey(
                bodyFont = bodyFont,
                sizePx = fontSizePx,
                bold = cleanBase.fontWeight == FontWeight.Bold,
                italic = cleanBase.fontStyle == FontStyle.Italic,
                languageTag = languageTag,
            )
            val baseMetrics = cache.fontMetrics(baseFontKey)
            if (!baseMetrics.ascent.isFinite() || !baseMetrics.descent.isFinite() ||
                baseMetrics.descent <= baseMetrics.ascent
            ) return null

            val targetBlockLineH = if (lineHeightMultiplier > 0f) {
                ReaderType.lineHeightOf(blockKind, fontSizePx, baseMetrics.naturalHeight * lineHeightMultiplier)
            } else {
                lineHeightPx
            }

            val shortBreaks = BooleanArray(text.length + 1)
            val legal = ReaderHyphenator.collectLegalBreaks(platformContext, hyphenLanguage, text, shortBreaks)
            val lang = languageTag?.takeIf { it.isNotBlank() } ?: "en"

            fun runMetrics(start: Int, end: Int): Pair<Float, Float> {
                var a = baseMetrics.ascent
                var d = baseMetrics.descent
                if (start < end) {
                    val m = cache.fontMetrics(fontKeys[start])
                    a = min(a, m.ascent)
                    d = max(d, m.descent)
                }
                return a to d
            }

            fun lineMetrics(runs: List<PositionedRun>): Pair<Float, Float> {
                var a = baseMetrics.ascent
                var d = baseMetrics.descent
                for (run in runs) {
                    val m = runMetrics(run.start, run.end)
                    a = min(a, m.first)
                    d = max(d, m.second)
                }
                return a to d
            }

            fun makeLine(
                lineStart: Int,
                visibleEnd: Int,
                indentLeft: Float,
                runs: List<PositionedRun>,
                visualRight: Float,
                hyphenX: Float,
                hyphenLayout: TextLayoutResult?,
                hyphenKey: PlatformFontKey?,
                lineTop: Float,
            ): PlannedTextLine {
                val available = contentWidthPx - indentLeft
                val horizontalShift = when (alignment) {
                    ReaderBlockAlign.CENTER -> max(0f, (available - visualRight) / 2f)
                    ReaderBlockAlign.RIGHT -> max(0f, available - visualRight)
                    else -> 0f
                }
                val lineLeft = indentLeft + horizontalShift
                val shiftedRuns = if (lineLeft == 0f) runs else runs.map {
                    it.copy(x = it.x + lineLeft)
                }
                val lineRight = lineLeft + visualRight
                if (hyphenLayout != null && hyphenKey != null) {
                    val hm = cache.hyphenMetrics(hyphenKey)
                    if (hyphenX + lineLeft + hm.inkRight + hm.padding > contentWidthPx + 0.01f) {
                        throw OverflowSignal()
                    }
                    if (lineRight > contentWidthPx + 0.01f) throw OverflowSignal()
                }
                val (ascent, descent) = lineMetrics(shiftedRuns)
                val naturalHeight = descent - ascent
                val targetHeight = max(naturalHeight, targetBlockLineH)
                val extraLeading = targetHeight - naturalHeight
                val topLeading = floor(extraLeading / 2f)
                val baseline = (lineTop + topLeading - ascent).roundToInt()
                val topInt = lineTop.roundToInt()
                val bottomInt = (lineTop + targetHeight).roundToInt().coerceAtLeast(topInt + 1)
                return PlannedTextLine(
                    start = lineStart,
                    visibleEnd = visibleEnd,
                    top = topInt.toFloat(),
                    bottom = bottomInt.toFloat(),
                    baseline = baseline.toFloat(),
                    contentLeft = lineLeft,
                    visualRight = lineRight,
                    runs = shiftedRuns,
                    hyphenX = hyphenX + lineLeft,
                    hyphenLayout = hyphenLayout,
                )
            }

            val segments = splitTextSegments(text)
            val builtLines = ArrayList<PlannedTextLine>(segments.size * 2)
            var topY = 0f

            try {
                segments.forEachIndexed { segIdx, seg ->
                    val segIndent = when {
                        // Android EnglishLayoutEngine.contentLeftFor: only multilingual suppresses resumed indent.
                        segIdx == 0 -> firstLineIndentPx
                        softBreakIndentPx > 0f && shouldIndentAfterSoftBreak(text, seg.start - 1) -> softBreakIndentPx
                        else -> 0f
                    }
                    val segContinues = continues && segIdx == segments.lastIndex
                    val atoms = tokenize(text, seg, fontKeys, styleAtChar, cache, lang)
                    if (atoms.isEmpty()) {
                        val naturalHeight = baseMetrics.descent - baseMetrics.ascent
                        val targetHeight = max(naturalHeight, targetBlockLineH)
                        val extraLeading = targetHeight - naturalHeight
                        val topLeading = floor(extraLeading / 2f)
                        val topInt = topY.roundToInt()
                        val bottomInt = (topY + targetHeight).roundToInt().coerceAtLeast(topInt + 1)
                        val baseline = (topY + topLeading - baseMetrics.ascent).roundToInt()
                        builtLines += PlannedTextLine(
                            start = seg.start,
                            visibleEnd = seg.start,
                            top = topInt.toFloat(),
                            bottom = bottomInt.toFloat(),
                            baseline = baseline.toFloat(),
                            contentLeft = 0f,
                            visualRight = 0f,
                            runs = emptyList(),
                        )
                        topY = bottomInt.toFloat()
                        return@forEachIndexed
                    }

                    if (alignment.allowsEnglishJustification()) {
                        val tokens = atoms.map { atom ->
                            val kind = when (atom.kind) {
                                AtomKind.Word -> Kind.WORD
                                AtomKind.Space -> Kind.SPACE
                                AtomKind.SoftHyphen -> Kind.SOFT_HYPHEN
                                else -> Kind.FIXED
                            }
                            EnglishLinePlanner.Token(
                                start = atom.start,
                                end = atom.end,
                                width = atom.width,
                                kind = kind,
                                breakAfter = atom.breakAfter,
                                boundaries = atom.graphemes,
                                hyphen = cache.hyphenMetrics(fontKeys[atom.start]).reservedWidth,
                            )
                        }
                        val rows = EnglishLinePlanner(
                            text = text,
                            tokens = tokens,
                            legal = legal,
                            measure = { index, from, to ->
                                val fk = fontKeys[atoms[index].start]
                                cache.advance(text, from, to, from, to, fk)
                            },
                            shortBreaks = shortBreaks,
                        ).plan(contentWidthPx, segIndent, segContinues)

                        rows.forEachIndexed { lineIdx, row ->
                            val indent = if (lineIdx == 0) segIndent else 0f
                            var cursorX = 0f
                            val runs = ArrayList<PositionedRun>(row.last - row.first + 1)
                            var hyphenX = 0f
                            var hyphenLayout: TextLayoutResult? = null
                            var hyphenKey: PlatformFontKey? = null
                            var lastAtomKey = fontKeys[atoms[row.last].start]
                            for (index in row.first..row.last) {
                                val atom = atoms[index]
                                val from = maxOf(row.start, atom.start)
                                val to = minOf(row.visibleEnd, atom.end)
                                if (atom.start >= row.visibleEnd && atom.kind != AtomKind.SoftHyphen) continue
                                when (atom.kind) {
                                    AtomKind.Space -> {
                                        if (atom.end > row.visibleEnd) continue
                                        cursorX += row.spaceWidth(atom.width, atom.start > 0 && text[atom.start - 1] in ".,")
                                    }
                                    AtomKind.Tab -> if (atom.end <= row.visibleEnd) cursorX += atom.width
                                    AtomKind.SoftHyphen -> {
                                        if (row.hyphenated && atom.end >= row.end) {
                                            hyphenX = cursorX
                                            hyphenKey = fontKeys[atom.start]
                                            hyphenLayout = cache.measure("-", styleAtChar[atom.start])
                                            cursorX += cache.hyphenMetrics(hyphenKey).reservedWidth
                                        }
                                    }
                                    AtomKind.NoBreakSpace -> if (to > from) {
                                        val runStyle = styleAtChar[from]
                                        val layout = cache.measure(text.substring(from, to), runStyle)
                                        val adv = cache.advance(text, from, to, from, to, fontKeys[from])
                                        runs += PositionedRun(from, to, cursorX, adv, layout, fontSizePx = fontSizePx)
                                        cursorX += adv
                                    }
                                    AtomKind.Object -> if (to > from) {
                                        cursorX += atom.width
                                    }
                                    AtomKind.Word -> if (to > from) {
                                        val runStyle = styleAtChar[from]
                                        val fk = fontKeys[from]
                                        val layout = cache.measure(text.substring(from, to), runStyle)
                                        val adv = cache.advance(text, from, to, from, to, fk)
                                        val scaled = adv * row.wordScale
                                        val singleWeight = ReaderFonts.isSingleWeightFamily(runStyle.fontFamily)
                                        runs += PositionedRun(
                                            start = from,
                                            end = to,
                                            x = cursorX,
                                            advance = scaled,
                                            layout = layout,
                                            scaleX = row.wordScale,
                                            syntheticBold = singleWeight && (runStyle.fontWeight?.weight ?: 400) >= FontWeight.Bold.weight,
                                            syntheticItalic = singleWeight && runStyle.fontStyle == FontStyle.Italic,
                                            fontSizePx = fontSizePx,
                                        )
                                        cursorX += scaled
                                        lastAtomKey = fk
                                        if (row.hyphenated && index == row.last) {
                                            hyphenX = cursorX
                                            hyphenKey = fk
                                            hyphenLayout = cache.measure("-", runStyle)
                                            cursorX += cache.hyphenMetrics(fk).reservedWidth
                                        }
                                    }
                                }
                            }
                            if (row.hyphenated && hyphenLayout == null) {
                                hyphenX = cursorX
                                hyphenKey = lastAtomKey
                                hyphenLayout = cache.measure("-", styleAtChar[atoms[row.last].start])
                                cursorX += cache.hyphenMetrics(lastAtomKey).reservedWidth
                            }
                            val line = makeLine(
                                lineStart = row.start,
                                visibleEnd = row.visibleEnd,
                                indentLeft = indent,
                                runs = runs,
                                visualRight = cursorX,
                                hyphenX = hyphenX,
                                hyphenLayout = hyphenLayout,
                                hyphenKey = hyphenKey,
                                lineTop = topY,
                            )
                            builtLines += line
                            topY = line.bottom
                        }
                    } else {
                        // Greedy CENTER / RIGHT path matching Android EnglishLayoutEngine.pickLine
                        val mutableAtoms = atoms.toMutableList()
                        var cursor = 0
                        while (cursor < mutableAtoms.size) {
                            val indent = if (cursor == 0) segIndent else 0f
                            val available = contentWidthPx - indent
                            if (!available.isFinite() || available <= WIDTH_EPSILON) return null
                            val (pickedEnd, visibleEnd) = pickLine(text, mutableAtoms, cursor, available, fontKeys, legal, cache)
                            val lineAtoms = mutableAtoms.subList(cursor, pickedEnd)
                            val hyphenAllowed = pickedEnd < mutableAtoms.size
                            var cx = 0f
                            val runs = ArrayList<PositionedRun>(lineAtoms.size)
                            var hyphenX = 0f
                            var hyphenLayout: TextLayoutResult? = null
                            var hyphenKey: PlatformFontKey? = null
                            for (atom in lineAtoms) {
                                if (atom.start >= visibleEnd && atom.kind != AtomKind.SoftHyphen) continue
                                when (atom.kind) {
                                    AtomKind.Space, AtomKind.Tab -> if (atom.end <= visibleEnd) cx += atom.width
                                    AtomKind.NoBreakSpace -> {
                                        val runStyle = styleAtChar[atom.start]
                                        val layout = cache.measure(text.substring(atom.start, atom.end), runStyle)
                                        runs += PositionedRun(atom.start, atom.end, cx, atom.width, layout, fontSizePx = fontSizePx)
                                        cx += atom.width
                                    }
                                    AtomKind.SoftHyphen -> {
                                        if (hyphenAllowed && atom.end >= lineAtoms.last().end) {
                                            hyphenX = cx
                                            hyphenKey = fontKeys[atom.start]
                                            hyphenLayout = cache.measure("-", styleAtChar[atom.start])
                                            cx += cache.hyphenMetrics(hyphenKey).reservedWidth
                                        }
                                    }
                                    AtomKind.Object -> cx += atom.width
                                    AtomKind.Word -> {
                                        val runStyle = styleAtChar[atom.start]
                                        val fk = fontKeys[atom.start]
                                        val layout = cache.measure(text.substring(atom.start, atom.end), runStyle)
                                        val adv = atom.width
                                        val singleWeight = ReaderFonts.isSingleWeightFamily(runStyle.fontFamily)
                                        runs += PositionedRun(
                                            start = atom.start,
                                            end = atom.end,
                                            x = cx,
                                            advance = adv,
                                            layout = layout,
                                            syntheticBold = singleWeight && (runStyle.fontWeight?.weight ?: 400) >= FontWeight.Bold.weight,
                                            syntheticItalic = singleWeight && runStyle.fontStyle == FontStyle.Italic,
                                            fontSizePx = fontSizePx,
                                        )
                                        cx += adv
                                        if (hyphenAllowed && atom.autoHyphen) {
                                            hyphenX = cx
                                            hyphenKey = fk
                                            hyphenLayout = cache.measure("-", runStyle)
                                            cx += cache.hyphenMetrics(fk).reservedWidth
                                        }
                                    }
                                }
                            }
                            val line = makeLine(
                                lineStart = lineAtoms.first().start,
                                visibleEnd = visibleEnd,
                                indentLeft = indent,
                                runs = runs,
                                visualRight = cx,
                                hyphenX = hyphenX,
                                hyphenLayout = hyphenLayout,
                                hyphenKey = hyphenKey,
                                lineTop = topY,
                            )
                            builtLines += line
                            topY = line.bottom
                            cursor = pickedEnd
                        }
                    }
                }
            } catch (_: OverflowSignal) {
                return null
            }

            if (builtLines.isEmpty()) return null
            return PlannedEnglishBlockLayout(text, builtLines, baseMetrics.descent, cache, baseStyle.color, linkColor)
        }

        private class OverflowSignal : RuntimeException(null, null)

        /** Exact port of Android `EnglishLayoutEngine.pickLine` + `autoHyphenSplit` + `emergencySplit`. */
        private fun pickLine(
            text: String,
            atoms: MutableList<TokenAtom>,
            lineStart: Int,
            available: Float,
            fontKeys: Array<PlatformFontKey>,
            legalBreaks: BooleanArray,
            cache: WordMeasureCache,
        ): Pair<Int, Int> {
            var visual = 0f
            var pendingSpace = 0f
            var bestEnd = -1
            var j = lineStart
            while (j < atoms.size) {
                val atom = atoms[j]
                if (atom.kind == AtomKind.SoftHyphen) {
                    if (visual + pendingSpace + cache.hyphenMetrics(fontKeys[atom.start]).reservedWidth <= available) {
                        bestEnd = j + 1
                    }
                    j++
                    continue
                }
                if (atom.kind == AtomKind.Space || atom.kind == AtomKind.Tab) {
                    pendingSpace += atom.width
                    j++
                    if (atom.breakAfter || j == atoms.size) bestEnd = j
                    continue
                }
                val candidate = visual + pendingSpace + atom.width
                if (candidate <= available + WIDTH_EPSILON) {
                    visual = candidate
                    pendingSpace = 0f
                    j++
                    if (atom.breakAfter || j == atoms.size) bestEnd = j
                    continue
                }
                if (bestEnd > lineStart) break
                if (atom.kind == AtomKind.Word) {
                    val remaining = available - visual - pendingSpace
                    val hyphenRes = cache.hyphenMetrics(fontKeys[atom.start]).reservedWidth
                    if (autoHyphenSplit(text, atoms, j, remaining - hyphenRes, fontKeys[atom.start], legalBreaks, cache)) {
                        bestEnd = j + 1
                        break
                    }
                    if (j == lineStart) {
                        emergencySplit(text, atoms, j, remaining, fontKeys[atom.start], cache)
                    }
                }
                bestEnd = maxOf(j, lineStart + 1)
                break
            }
            val end = maxOf(bestEnd, lineStart + 1)
            var visibleEnd = atoms[lineStart].start
            for (i in end - 1 downTo lineStart) {
                val a = atoms[i]
                if (a.kind != AtomKind.Space && a.kind != AtomKind.Tab && a.kind != AtomKind.SoftHyphen) {
                    visibleEnd = a.end
                    break
                }
            }
            return end to visibleEnd
        }

        private fun autoHyphenSplit(
            text: String,
            atoms: MutableList<TokenAtom>,
            index: Int,
            remaining: Float,
            fk: PlatformFontKey,
            legalBreaks: BooleanArray,
            cache: WordMeasureCache,
        ): Boolean {
            if (remaining <= 0f) return false
            val atom = atoms[index]
            val grams = atom.graphemes
            var bestK = -1
            var bestEnd = atom.start
            var bestWidth = 0f
            for (k in 1 until grams.size - 1) {
                if (!legalBreaks[grams[k]]) continue
                val end = grams[k]
                val w = cache.advance(text, atom.start, end, atom.start, end, fk)
                if (w <= remaining) {
                    bestK = k
                    bestEnd = end
                    bestWidth = w
                } else break
            }
            if (bestK <= 0) return false
            val rightWidth = cache.advance(text, bestEnd, atom.end, bestEnd, atom.end, fk)
            atoms[index] = TokenAtom(atom.start, bestEnd, atom.kind, bestWidth, true, grams.copyOfRange(0, bestK + 1), autoHyphen = true)
            atoms.add(index + 1, TokenAtom(bestEnd, atom.end, atom.kind, rightWidth, atom.breakAfter, grams.copyOfRange(bestK, grams.size)))
            return true
        }

        private fun emergencySplit(
            text: String,
            atoms: MutableList<TokenAtom>,
            index: Int,
            available: Float,
            fk: PlatformFontKey,
            cache: WordMeasureCache,
        ) {
            val atom = atoms[index]
            val grams = atom.graphemes
            var bestK = -1
            var bestEnd = atom.start
            var bestWidth = 0f
            for (k in 1 until grams.size) {
                val end = grams[k]
                val w = cache.advance(text, atom.start, end, atom.start, end, fk)
                if (w <= available + WIDTH_EPSILON) {
                    bestK = k
                    bestEnd = end
                    bestWidth = w
                } else break
            }
            if (bestK <= 0) {
                bestK = 1
                bestEnd = grams[1]
                bestWidth = cache.advance(text, atom.start, bestEnd, atom.start, bestEnd, fk)
            }
            if (bestEnd >= atom.end) return
            atoms[index] = TokenAtom(atom.start, bestEnd, atom.kind, bestWidth, false, grams.copyOfRange(0, bestK + 1))
            atoms.add(index + 1, TokenAtom(bestEnd, atom.end, atom.kind, max(0f, atom.width - bestWidth), atom.breakAfter, grams.copyOfRange(bestK, grams.size)))
        }

        private fun IntArray.containsSorted(target: Int): Boolean {
            var lo = 0
            var hi = size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val v = this[mid]
                when {
                    v < target -> lo = mid + 1
                    v > target -> hi = mid - 1
                    else -> return true
                }
            }
            return false
        }

        /**
         * Exact port of Android `EnglishTokenizer.tokenize`:
         * uses both `graphemeClusterBoundaries` and `lineBreakBoundaries`, and classifies
         * `Word`, `Space`, `Tab`, `NoBreakSpace`, `SoftHyphen`, `Object`.
         */
        private fun tokenize(
            text: String,
            segment: TextSegment,
            fontKeys: Array<PlatformFontKey>,
            styles: Array<TextStyle>,
            cache: WordMeasureCache,
            languageTag: String,
        ): List<TokenAtom> {
            val s = segment.start.coerceIn(0, text.length)
            val e = segment.end.coerceIn(s, text.length)
            if (s >= e) return emptyList()
            val slice = text.substring(s, e)
            val localGrams = graphemeClusterBoundaries(slice, languageTag)
            val localBreaks = lineBreakBoundaries(slice, languageTag)
            val graphemes = IntArray(localGrams.size) { s + localGrams[it] }
            val lineBreaks = IntArray(localBreaks.size) { s + localBreaks[it] }

            fun classify(start: Int, end: Int): AtomKind {
                if (end - start == 1) {
                    when (text[start]) {
                        '\u00AD' -> return AtomKind.SoftHyphen
                        '\uFFFC' -> return AtomKind.Object
                    }
                }
                var allSpace = true
                var allTab = true
                var allNoBreak = true
                for (i in start until end) {
                    val c = text[i]
                    if (c != ' ') allSpace = false
                    if (c != '\t') allTab = false
                    if (c != '\u00A0' && c != '\u202F' && c != '\u2007' && c != '\u2060') allNoBreak = false
                }
                return when {
                    allSpace -> AtomKind.Space
                    allTab -> AtomKind.Tab
                    allNoBreak -> AtomKind.NoBreakSpace
                    else -> AtomKind.Word
                }
            }

            val atoms = ArrayList<TokenAtom>()
            var atomStart = -1
            var atomEnd = -1
            var atomKind = AtomKind.Word
            var atomKey = fontKeys[s]
            val atomGraphemes = ArrayList<Int>()

            fun closeAtom() {
                if (atomStart < 0) return
                val width = when (atomKind) {
                    AtomKind.SoftHyphen -> 0f
                    AtomKind.Object -> 0f
                    AtomKind.Tab -> maxOf(
                        cache.advance(text, atomStart, atomEnd, atomStart, atomEnd, atomKey),
                        cache.spaceWidth(atomKey) * 4f,
                    )
                    AtomKind.Space -> cache.spaceWidth(atomKey) * (atomEnd - atomStart)
                    AtomKind.NoBreakSpace, AtomKind.Word ->
                        cache.advance(text, atomStart, atomEnd, atomStart, atomEnd, atomKey)
                }
                val endsAtBreak = lineBreaks.containsSorted(atomEnd)
                val breakAfter = when (atomKind) {
                    AtomKind.Space, AtomKind.Tab, AtomKind.SoftHyphen -> true
                    else -> endsAtBreak || atomEnd >= e
                }
                atoms += TokenAtom(
                    start = atomStart,
                    end = atomEnd,
                    kind = atomKind,
                    width = width,
                    breakAfter = breakAfter,
                    graphemes = atomGraphemes.toIntArray(),
                )
                atomStart = -1
                atomEnd = -1
                atomGraphemes.clear()
            }

            var i = 0
            while (i < graphemes.size - 1) {
                val gStart = graphemes[i]
                val gEnd = graphemes[i + 1]
                val kind = classify(gStart, gEnd)
                val fk = fontKeys[gStart]
                val styleChanged = i > 0 && (fontKeys[gStart] != fontKeys[gStart - 1] || styles[gStart] != styles[gStart - 1])
                val previousBreak = i > 0 && lineBreaks.containsSorted(gStart)
                val kindChanged = atomStart >= 0 && atomKind != kind
                val specialIsolated = atomStart >= 0 &&
                    (kind == AtomKind.SoftHyphen || kind == AtomKind.Object)
                if (atomStart >= 0 && (styleChanged || previousBreak || kindChanged || specialIsolated)) {
                    closeAtom()
                }
                if (atomStart < 0) {
                    atomStart = gStart
                    atomKind = kind
                    atomKey = fk
                    atomGraphemes += gStart
                }
                atomEnd = gEnd
                atomGraphemes += gEnd
                if (kind == AtomKind.SoftHyphen || kind == AtomKind.Object) {
                    closeAtom()
                }
                i++
            }
            closeAtom()
            return atoms
        }
    }
}
