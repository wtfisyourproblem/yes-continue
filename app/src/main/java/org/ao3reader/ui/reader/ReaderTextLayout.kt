package org.ao3reader.ui.reader

import android.graphics.Canvas
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextDirectionHeuristics
import org.ao3reader.core.model.ReaderBlockAlign
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import org.ao3reader.core.model.IndentPolicy
import org.ao3reader.core.model.LanguageEvidence
import org.ao3reader.core.model.LanguageRoute
import org.ao3reader.core.model.ReaderBodyFont
import java.util.concurrent.ExecutorService
import kotlin.math.roundToInt
import java.util.concurrent.Executors

interface ReaderTextLayout {
    val text: String
    val lineCount: Int
    fun getLineStart(line: Int): Int
    fun getLineEnd(line: Int): Int
    fun getLineTop(line: Int): Int
    fun getLineBottom(line: Int): Int
    fun getLineBaseline(line: Int): Int
    fun getLineLeft(line: Int): Float
    fun getLineWidth(line: Int): Float
    fun getLineRight(line: Int): Float = getLineLeft(line) + getLineWidth(line)
    fun getLineAlignment(line: Int): ReaderBlockAlign = ReaderBlockAlign.DEFAULT
    fun getLineForVertical(y: Int): Int
    fun getLineForOffset(offset: Int): Int
    fun getPrimaryHorizontal(offset: Int): Float
    fun getOffsetForHorizontal(line: Int, x: Float): Int

    /** 双向行的视觉片段，null 表示使用原有的单向行几何。 */
    fun bidiRanges(line: Int, from: Int, to: Int): List<ClosedFloatingPointRange<Float>>? = null
    fun isRtlAt(offset: Int): Boolean = false

    /** 选区右开端点 [to] 在它末字所属行上的视觉 x。 */
    fun selectionEndX(to: Int): Float {
        if (lineCount <= 0) return 0f
        val end = to.coerceIn(0, text.length)
        if (end <= 0) return getPrimaryHorizontal(0)
        return selectionEndXOnLine(end, getLineForOffset(end - 1))
    }

    fun selectionEndXOnLine(to: Int, line: Int): Float {
        if (lineCount <= 0) return 0f
        val end = to.coerceIn(0, text.length)
        val lastLine = line.coerceIn(0, lineCount - 1)
        if (end > 0) {
            bidiRanges(lastLine, end - 1, end)?.firstOrNull()?.let {
                return if (isRtlAt(end - 1)) it.start else it.endInclusive
            }
        }
        return if (end >= getLineEnd(lastLine)) getLineRight(lastLine) else getPrimaryHorizontal(end)
    }

    fun drawLines(canvas: Canvas, fromLine: Int, toLine: Int, painter: ClusterPainter)

    fun visualWidthOf(line: Int): Float = 0f
}

/** 一段「语言证据一致、结构一致」的文本：`[start, end)`。 */
data class LangBlock(
    val start: Int,
    val end: Int,
    val route: LanguageRoute,
    val languageTag: String? = null,
    val languageEvidence: LanguageEvidence = LanguageEvidence.NONE,
    val paragraphId: Int = NO_PARAGRAPH,
    val kind: BlockKind = BlockKind.Body,
    val alignment: ReaderBlockAlign = ReaderBlockAlign.DEFAULT,
    val preformatted: Boolean = false,
    val indentFirstLine: Boolean = false,
    /** 段内显式软换行位置（整章原文 UTF-16 offset，指向换行符本身）。 */
    val softBreakOffsets: List<Int> = emptyList(),
    val bodyFont: ReaderBodyFont = ReaderBodyFont.SYSTEM,
    /** 本块在下一片中还有同一段的文字。 */
    val continues: Boolean = false,
    val resumed: Boolean = false,
) {
    internal val textLocale = languageTag?.takeIf {
        route == LanguageRoute.OTHER && !it.substringBefore('-').equals("zh", true)
    }?.let(java.util.Locale::forLanguageTag)
    internal val multilingual = textLocale?.language in MULTILINGUAL_BODY_LANGUAGES

    companion object {
        const val NO_PARAGRAPH = Int.MIN_VALUE
    }
}

/** 把相邻、同一真实段落且路由/结构完全一致的块并起来。 */
fun mergeLangBlocks(blocks: List<LangBlock>): List<LangBlock> {
    if (blocks.size <= 1) return blocks
    val out = ArrayList<LangBlock>(blocks.size)
    for (block in blocks) {
        val last = out.lastOrNull()
        if (last != null && last.end == block.start &&
            last.alignment == ReaderBlockAlign.DEFAULT && block.alignment == ReaderBlockAlign.DEFAULT &&
            last.route == block.route && last.paragraphId == block.paragraphId &&
            last.kind == block.kind && last.preformatted == block.preformatted &&
            last.indentFirstLine == block.indentFirstLine &&
            last.languageTag == block.languageTag && last.continues == block.continues &&
            last.resumed == block.resumed &&
            last.bodyFont == block.bodyFont
        ) {
            out[out.size - 1] = last.copy(
                end = block.end,
                softBreakOffsets = last.softBreakOffsets + block.softBreakOffsets,
            )
        } else {
            out += block
        }
    }
    return out
}

internal const val LAYOUT_ROUTING_VERSION = 27
internal const val USE_MIXED_LAYOUT = true

internal fun layoutSpecKey(
    text: CharSequence,
    width: Int,
    fontPx: Float,
    lineHeightPx: Float,
    spans: List<LayoutSpan>,
    objects: List<LayoutObject>,
    blocks: List<LangBlock> = emptyList(),
    scheme: String = "",
    indentPolicy: IndentPolicy = IndentPolicy(),
    preserveStyles: Boolean = true,
    typefaceKey: String = "",
): String {
    val request = readerLayoutRequest(
        text = text,
        widthPx = width.toFloat(),
        fontPx = fontPx,
        lineHeightPx = lineHeightPx,
        lineSpacingMultiplier = 1f,
        typefaceKey = typefaceKey,
        indentPolicy = indentPolicy,
        preserveStyles = preserveStyles,
        spans = spans,
        objects = objects,
        blocks = blocks,
    )
    return buildString(128) {
        append(request.key()).append('|')
        append(scheme)
        if (text is Spanned) text.getSpans(0, text.length, ReaderRunSpan::class.java).forEach {
            append('/').append(it.fingerprint)
        }
        if (text is Spanned) text.getSpans(0, text.length, SoftBreakIndentSpan::class.java).forEach {
            append('/').append(text.getSpanStart(it))
        }
        if (text is Spanned) text.getSpans(0, text.length, ParagraphIndentSpan::class.java).forEach {
            append('/').append(text.getSpanStart(it))
        }
    }
}

fun interface ClusterPainter {
    fun draw(text: String, start: Int, end: Int, x: Float, baseline: Float, sourceOffset: Int)
}

/** 排版专用线程。 */
internal object ReaderLayoutThread {
    val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "reader-layout").apply { priority = Thread.NORM_PRIORITY - 1 }
    }

    val main: Handler by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    var cancelledTasks = 0
        private set

    internal fun onTaskCancelled() {
        cancelledTasks++
    }
}

internal class LayoutCancelToken {
    @Volatile
    var isCancelled = false
        private set

    fun cancel() {
        isCancelled = true
    }

    fun checkpoint() {
        if (!isCancelled) return
        ReaderLayoutThread.onTaskCancelled()
        throw LayoutCancelled()
    }
}

internal class LayoutCancelled : RuntimeException(null, null, false, false)

class StaticTextLayout(
    override val text: String,
    private val layout: StaticLayout,
    private val alignment: ReaderBlockAlign = ReaderBlockAlign.DEFAULT,
) : ReaderTextLayout {

    override val lineCount: Int get() = layout.lineCount

    override fun getLineStart(line: Int): Int = layout.getLineStart(line)

    override fun getLineEnd(line: Int): Int = layout.getLineEnd(line)

    override fun getLineTop(line: Int): Int = layout.getLineTop(line)

    override fun getLineBottom(line: Int): Int = layout.getLineBottom(line)

    override fun getLineBaseline(line: Int): Int = layout.getLineBaseline(line)

    override fun getLineLeft(line: Int): Float = layout.getLineLeft(line)

    override fun getLineWidth(line: Int): Float = layout.getLineWidth(line)

    override fun getLineRight(line: Int): Float = layout.getLineRight(line)

    override fun getLineAlignment(line: Int): ReaderBlockAlign = alignment

    override fun getLineForVertical(y: Int): Int = layout.getLineForVertical(y)

    override fun getLineForOffset(offset: Int): Int = layout.getLineForOffset(offset)

    private val hasBidi by lazy(LazyThreadSafetyMode.NONE) {
        text.any { it.code >= 0x590 } && java.text.Bidi.requiresBidi(text.toCharArray(), 0, text.length)
    }

    override fun isRtlAt(offset: Int) = hasBidi && offset in text.indices && layout.isRtlCharAt(offset)

    override fun getPrimaryHorizontal(offset: Int): Float {
        if (hasBidi && offset in text.indices &&
            layout.isRtlCharAt(offset) != (layout.getParagraphDirection(layout.getLineForOffset(offset)) < 0)
        ) return layout.getSecondaryHorizontal(offset)
        return layout.getPrimaryHorizontal(offset)
    }

    override fun bidiRanges(line: Int, from: Int, to: Int): List<ClosedFloatingPointRange<Float>>? {
        if (!hasBidi) return null
        val start = maxOf(from, layout.getLineStart(line))
        val end = minOf(to, layout.getLineEnd(line))
        if (end <= start) return emptyList()
        val path = android.graphics.Path()
        layout.getSelectionPath(start, end, path)
        val y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2
        val clip = android.graphics.Region(layout.getLineLeft(line).toInt(), y,
            kotlin.math.ceil(layout.getLineRight(line)).toInt(), y + 1)
        val region = android.graphics.Region()
        region.setPath(path, clip)
        val iterator = android.graphics.RegionIterator(region)
        val box = android.graphics.Rect()
        return buildList {
            while (iterator.next(box)) add(box.left.toFloat()..box.right.toFloat())
        }
    }

    override fun getOffsetForHorizontal(line: Int, x: Float): Int =
        layout.getOffsetForHorizontal(line, x)

    override fun drawLines(canvas: Canvas, fromLine: Int, toLine: Int, painter: ClusterPainter) {
        if (lineCount == 0) return
        val top = getLineTop(fromLine.coerceIn(0, lineCount - 1))
        val bottom = getLineBottom(toLine.coerceIn(0, lineCount - 1))
        canvas.save()
        canvas.clipRect(0f, top.toFloat(), canvas.width.toFloat(), bottom.toFloat())
        layout.draw(canvas)
        canvas.restore()
    }

    override fun visualWidthOf(line: Int): Float = getLineWidth(line)
}

class CompositeTextLayout(
    override val text: String,
    private val segments: List<Segment>,
    override val lineCount: Int,
    private val firstLine: IntArray,
    private val segmentOfLine: IntArray,
) : ReaderTextLayout {

    class Segment(
        val start: Int,
        val end: Int,
        val top: Int,
        val layout: ReaderTextLayout,
    ) {
        /** 段尾被剥离的换行数。1 个 = 正常段距，2 个 = 多一个空行，以此类推。 */
        var trailingBreaks: Int = 0
    }

    init {
        require(segments.isNotEmpty()) { "composite layout needs at least one segment" }
    }

    private fun segOf(globalLine: Int): Int = segmentOfLine[globalLine.coerceIn(0, lineCount - 1)]

    private fun localLine(globalLine: Int, segIndex: Int): Int {
        val seg = segments[segIndex]
        val local = globalLine.coerceIn(0, lineCount - 1) - firstLine[segIndex]
        return local.coerceIn(0, (seg.layout.lineCount - 1).coerceAtLeast(0))
    }

    private fun segOfOffset(offset: Int): Int {
        var lo = 0
        var hi = segments.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (segments[mid].start <= offset) lo = mid else hi = mid - 1
        }
        return lo
    }

    private fun segOfVertical(y: Int): Int {
        var lo = 0
        var hi = segments.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (segments[mid].top <= y) lo = mid else hi = mid - 1
        }
        return lo
    }

    override fun getLineStart(line: Int): Int {
        val i = segOf(line)
        val seg = segments[i]
        return (seg.start + seg.layout.getLineStart(localLine(line, i))).coerceIn(seg.start, seg.end)
    }

    override fun getLineEnd(line: Int): Int {
        val i = segOf(line)
        val seg = segments[i]
        val end = seg.start + seg.layout.getLineEnd(localLine(line, i))
        return end.coerceIn(getLineStart(line), seg.end)
    }

    override fun getLineTop(line: Int): Int {
        val i = segOf(line)
        return segments[i].top + segments[i].layout.getLineTop(localLine(line, i))
    }

    override fun getLineBottom(line: Int): Int {
        val i = segOf(line)
        return segments[i].top + segments[i].layout.getLineBottom(localLine(line, i))
    }

    override fun getLineBaseline(line: Int): Int {
        val i = segOf(line)
        return segments[i].top + segments[i].layout.getLineBaseline(localLine(line, i))
    }

    override fun getLineLeft(line: Int): Float {
        val i = segOf(line)
        return segments[i].layout.getLineLeft(localLine(line, i))
    }

    override fun getLineRight(line: Int): Float {
        val i = segOf(line)
        return segments[i].layout.getLineRight(localLine(line, i))
    }

    override fun getLineAlignment(line: Int): ReaderBlockAlign {
        val i = segOf(line)
        return segments[i].layout.getLineAlignment(localLine(line, i))
    }

    override fun getLineWidth(line: Int): Float {
        val i = segOf(line)
        return segments[i].layout.getLineWidth(localLine(line, i))
    }

    override fun visualWidthOf(line: Int): Float {
        val i = segOf(line)
        return segments[i].layout.visualWidthOf(localLine(line, i))
    }

    override fun getLineForVertical(y: Int): Int {
        val i = segOfVertical(y)
        val seg = segments[i]
        if (seg.layout.lineCount == 0) return firstLine[i]
        val local = seg.layout.getLineForVertical(y - seg.top)
            .coerceIn(0, seg.layout.lineCount - 1)
        return firstLine[i] + local
    }

    override fun getLineForOffset(offset: Int): Int {
        val i = segOfOffset(offset.coerceIn(0, text.length))
        val seg = segments[i]
        if (seg.layout.lineCount == 0) return firstLine[i]
        val local = (offset - seg.start).coerceIn(0, seg.layout.text.length)
        val line = seg.layout.getLineForOffset(local).coerceIn(0, seg.layout.lineCount - 1)
        return firstLine[i] + line
    }

    override fun isRtlAt(offset: Int): Boolean {
        val seg = segments[segOfOffset(offset)]
        return seg.layout.isRtlAt(offset - seg.start)
    }

    override fun bidiRanges(line: Int, from: Int, to: Int): List<ClosedFloatingPointRange<Float>>? {
        val i = segOf(line)
        val seg = segments[i]
        return seg.layout.bidiRanges(localLine(line, i), from - seg.start, to - seg.start)
    }

    override fun getPrimaryHorizontal(offset: Int): Float {
        val i = segOfOffset(offset.coerceIn(0, text.length))
        val seg = segments[i]
        if (seg.layout.lineCount == 0) return 0f
        val local = (offset - seg.start).coerceIn(0, seg.layout.text.length)
        return seg.layout.getPrimaryHorizontal(local)
    }

    override fun getOffsetForHorizontal(line: Int, x: Float): Int {
        val i = segOf(line)
        val seg = segments[i]
        if (seg.layout.lineCount == 0) return seg.start
        val local = seg.layout.getOffsetForHorizontal(localLine(line, i), x)
        return (seg.start + local).coerceIn(seg.start, seg.end)
    }

    override fun drawLines(canvas: Canvas, fromLine: Int, toLine: Int, painter: ClusterPainter) {
        if (lineCount == 0) return
        val lo = fromLine.coerceIn(0, lineCount - 1)
        val hi = toLine.coerceIn(lo, lineCount - 1)
        var i = segmentOfLine[lo]
        while (i < segments.size) {
            val seg = segments[i]
            val segFirst = firstLine[i]
            if (segFirst > hi) break
            val segLast = segFirst + seg.layout.lineCount - 1
            val from = maxOf(lo, segFirst)
            val to = minOf(hi, segLast)
            if (from <= to) {
                canvas.save()
                canvas.translate(0f, seg.top.toFloat())
                seg.layout.drawLines(canvas, from - segFirst, to - segFirst, painter)
                canvas.restore()
            }
            i++
        }
    }
}

internal enum class BlockEngineKind { ENGLISH, MIXED, MULTILINGUAL, STATIC }

internal data class BlockLayoutPlan(
    val engine: BlockEngineKind,
    val staticJustification: StaticJustificationPolicy = StaticJustificationPolicy.NONE,
    val adaptIndent: Boolean = false,
)

internal fun planFor(block: LangBlock): BlockLayoutPlan {
    val justification = if (!block.kind.headingLike && !block.preformatted &&
        (block.alignment == ReaderBlockAlign.DEFAULT || block.alignment == ReaderBlockAlign.JUSTIFY)
    ) {
        StaticJustificationPolicy.SYSTEM_INTER_WORD
    } else {
        StaticJustificationPolicy.NONE
    }
    val chinese = block.route == LanguageRoute.ZH_HANS ||
        (USE_MIXED_LAYOUT && block.languageTag?.substringBefore('-').equals("zh", ignoreCase = true))
    val engine = when {
        block.kind.headingLike || block.preformatted -> BlockEngineKind.STATIC
        chinese ->
            if (block.alignment == ReaderBlockAlign.CENTER || block.alignment == ReaderBlockAlign.RIGHT) {
                BlockEngineKind.STATIC
            } else {
                BlockEngineKind.MIXED
            }
        block.multilingual && block.alignment.allowsEnglishJustification() -> BlockEngineKind.MULTILINGUAL
        block.route == LanguageRoute.EN ->
            if (block.alignment.isEnglishBodySupported()) BlockEngineKind.ENGLISH else BlockEngineKind.STATIC
        else -> BlockEngineKind.STATIC
    }
    return BlockLayoutPlan(
        engine = engine,
        staticJustification = justification,
        adaptIndent = engine == BlockEngineKind.STATIC &&
            block.alignment == ReaderBlockAlign.DEFAULT &&
            !block.kind.headingLike &&
            !block.preformatted,
    )
}

internal fun buildReaderTextLayout(
    text: CharSequence,
    paint: TextPaint,
    widthPx: Float,
    fontPx: Float,
    lineHeightPx: Float,
    lineSpacingMultiplier: Float,
    locale: String,
    typeface: Typeface,
    textSpans: List<LayoutSpan>,
    inlineObjects: List<LayoutObject>,
    blocks: List<LangBlock> = emptyList(),
    indentPolicy: IndentPolicy = IndentPolicy(),
    cancel: LayoutCancelToken? = null,
    fontSet: ReaderFontSet? = null,
): ReaderTextLayout {
    val merged = mergeLangBlocks(blocks).filter { it.end > it.start }.ifEmpty {
        if (USE_MIXED_LAYOUT && locale.startsWith("zh") && text.isNotEmpty()) {
            listOf(LangBlock(0, text.length, LanguageRoute.ZH_HANS))
        } else emptyList()
    }
    val fonts = BlockFontResolver(fontSet, typeface, fontPx, lineSpacingMultiplier, lineHeightPx)
    val plans = merged.map { planFor(it) }
    if (plans.none { it.engine == BlockEngineKind.ENGLISH || it.engine == BlockEngineKind.MIXED ||
            it.engine == BlockEngineKind.MULTILINGUAL }) {
        return buildLegacyChapterLayout(
            text, paint, widthPx, fontPx, lineHeightPx, lineSpacingMultiplier, fonts,
            textSpans, inlineObjects, blocks, cancel,
        )
    }
    return buildRoutedChapterLayout(
        text, paint, widthPx, fontPx, lineHeightPx, lineSpacingMultiplier, fonts,
        textSpans, inlineObjects, merged, plans, indentPolicy, cancel,
    )
}

private class BlockFontResolver(
    private val fontSet: ReaderFontSet?,
    fallbackTypeface: Typeface,
    private val fontPx: Float,
    private val lineHeightMultiplier: Float,
    private val baseLineHeightPx: Float,
) {
    private val fallbackFace: ReaderFontFace =
        ReaderFontFaces.synthetic(ReaderBodyFont.SYSTEM, fallbackTypeface, key = "fallback")

    fun face(font: ReaderBodyFont): ReaderFontFace =
        if (fontSet == null) fallbackFace else fontSet.face(font)

    fun lineHeightPx(font: ReaderBodyFont): Float {
        if (fontSet == null || font == ReaderBodyFont.SYSTEM) return baseLineHeightPx
        return fontSet.naturalLineHeight(font, fontPx) * lineHeightMultiplier
    }
}

private fun buildLegacyChapterLayout(
    text: CharSequence,
    paint: TextPaint,
    widthPx: Float,
    fontPx: Float,
    lineHeightPx: Float,
    lineSpacingMultiplier: Float,
    fonts: BlockFontResolver,
    textSpans: List<LayoutSpan>,
    inlineObjects: List<LayoutObject>,
    blocks: List<LangBlock>,
    cancel: LayoutCancelToken?,
): ReaderTextLayout {
    val sourceText = text.toString()
    val spanned = text as? Spanned
    val softMarkers = spanned?.getSpans(0, text.length, SoftBreakIndentSpan::class.java).orEmpty()
    val paragraphMarkers = spanned?.getSpans(0, text.length, ParagraphIndentSpan::class.java).orEmpty()
    val insertions = softMarkers.map { spanned!!.getSpanEnd(it) } +
        paragraphMarkers.map { spanned!!.getSpanStart(it) }
    if (insertions.isEmpty()) return buildUnindentedReaderTextLayout(text, paint, widthPx, fontPx, lineHeightPx,
        lineSpacingMultiplier, fonts, textSpans, inlineObjects, blocks, cancel)
    val adapted = LegacyIndentAdapter.adapt(
        sourceText = sourceText,
        spanned = spanned,
        insertions = insertions,
        fontPx = fontPx,
        typeface = fonts.face(ReaderBodyFont.SYSTEM).regularTypeface,
        textSpans = textSpans,
        inlineObjects = inlineObjects,
        blocks = blocks,
        fontFaceFor = { font -> fonts.face(font) },
    ) ?: return buildUnindentedReaderTextLayout(text, paint, widthPx, fontPx, lineHeightPx,
        lineSpacingMultiplier, fonts, textSpans, inlineObjects, blocks, cancel)
    val layout = buildUnindentedReaderTextLayout(adapted.display, paint, widthPx, fontPx, lineHeightPx,
        lineSpacingMultiplier, fonts, adapted.spans, adapted.objects, adapted.blocks, cancel)
    return IndentedReaderLayout(sourceText, layout, adapted.map)
}

private fun buildUnindentedReaderTextLayout(
    text: CharSequence,
    paint: TextPaint,
    widthPx: Float,
    fontPx: Float,
    lineHeightPx: Float,
    lineSpacingMultiplier: Float,
    fonts: BlockFontResolver,
    textSpans: List<LayoutSpan>,
    inlineObjects: List<LayoutObject>,
    blocks: List<LangBlock> = emptyList(),
    cancel: LayoutCancelToken? = null,
): ReaderTextLayout {
    cancel?.checkpoint()
    val plain = text.toString()
    val merged = mergeLangBlocks(blocks).filter { it.end > it.start }
    if (merged.size <= 1) {
        val only = merged.firstOrNull()
        val kind = only?.kind ?: BlockKind.Body
        val plan = if (only != null) {
            planFor(only)
        } else {
            BlockLayoutPlan(
                engine = BlockEngineKind.STATIC,
                staticJustification = StaticJustificationPolicy.SYSTEM_INTER_WORD,
            )
        }
        return buildStatic(
            text, paint, widthPx, lineSpacingMultiplier,
            headingLike = kind.headingLike,
            justification = plan.staticJustification,
            alignment = only?.alignment ?: ReaderBlockAlign.DEFAULT,
            locale = only?.textLocale,
        )
    }

    val segments = ArrayList<CompositeTextLayout.Segment>(merged.size)
    var top = 0
    var lineTotal = 0
    val firstLine = IntArray(merged.size)
    for ((index, block) in merged.withIndex()) {
        // 段落边界是唯一能安全撒手的地方：已排出来的那几段本来就是废的，直接退。
        cancel?.checkpoint()
        // 必须剥离段尾换行。
        var contentEnd = block.end
        while (contentEnd > block.start && plain[contentEnd - 1] == '\n') contentEnd--
        val trailingBreaks = block.end - contentEnd
        // 切片走 SpannableStringBuilder(源, start, end)：它会把落在区间内的 span 裁剪并平移成段内坐标。
        val slice: CharSequence = if (contentEnd > block.start) {
            if (text is Spanned) {
                SpannableStringBuilder(text, block.start, contentEnd)
            } else {
                plain.substring(block.start, contentEnd)
            }
        } else {
            "\n"
        }
        val sliceSpans = clipSpans(textSpans, block.start, contentEnd)
        val sliceObjects = clipObjects(inlineObjects, block.start, contentEnd)
        val lineHeight = ReaderType.lineHeightOf(block.kind, fontPx, fonts.lineHeightPx(block.bodyFont))
        val plan = planFor(block)
        val layout = buildStatic(
            slice, paint, widthPx, lineSpacingMultiplier,
            headingLike = block.kind.headingLike,
            justification = plan.staticJustification,
            alignment = block.alignment,
            locale = block.textLocale,
        )
        firstLine[index] = lineTotal
        segments += CompositeTextLayout.Segment(block.start, block.end, top, layout).also {
            it.trailingBreaks = trailingBreaks
        }
        lineTotal += layout.lineCount
        if (layout.lineCount > 0) {
            val blankLine = lineHeight.roundToInt().coerceAtLeast(1)
            top += layout.getLineBottom(layout.lineCount - 1) +
                ((trailingBreaks - 1).coerceAtLeast(0) * blankLine)
        }
    }

    val segmentOfLine = IntArray(lineTotal)
    for (i in segments.indices) {
        val count = segments[i].layout.lineCount
        for (k in 0 until count) {
            val line = firstLine[i] + k
            if (line < lineTotal) segmentOfLine[line] = i
        }
    }
    return CompositeTextLayout(plain, segments, lineTotal, firstLine, segmentOfLine)
}

private fun buildRoutedChapterLayout(
    text: CharSequence,
    paint: TextPaint,
    widthPx: Float,
    fontPx: Float,
    lineHeightPx: Float,
    lineSpacingMultiplier: Float,
    fonts: BlockFontResolver,
    textSpans: List<LayoutSpan>,
    inlineObjects: List<LayoutObject>,
    merged: List<LangBlock>,
    plans: List<BlockLayoutPlan>,
    indentPolicy: IndentPolicy,
    cancel: LayoutCancelToken?,
): ReaderTextLayout {
    val plain = text.toString()
    val segments = ArrayList<CompositeTextLayout.Segment>(merged.size)
    var top = 0
    var lineTotal = 0
    val firstLine = IntArray(merged.size)
    for ((index, block) in merged.withIndex()) {
        cancel?.checkpoint()
        var contentEnd = block.end
        while (contentEnd > block.start && plain[contentEnd - 1] == '\n') contentEnd--
        val trailingBreaks = block.end - contentEnd
        val slice: CharSequence = if (contentEnd > block.start) {
            if (text is Spanned) {
                SpannableStringBuilder(text, block.start, contentEnd)
            } else {
                plain.substring(block.start, contentEnd)
            }
        } else {
            "\n"
        }
        val sliceSpans = clipSpans(textSpans, block.start, contentEnd)
        val sliceObjects = clipObjects(inlineObjects, block.start, contentEnd)
        val lineHeight = ReaderType.lineHeightOf(block.kind, fontPx, fonts.lineHeightPx(block.bodyFont))
        val layout = buildRoutedBlockLayout(
            slice = slice,
            sliceSpans = sliceSpans,
            sliceObjects = sliceObjects,
            block = block,
            plan = plans[index],
            offsetBase = block.start,
            paint = paint,
            widthPx = widthPx,
            fontPx = fontPx,
            lineHeightPx = lineHeight,
            lineSpacingMultiplier = lineSpacingMultiplier,
            fonts = fonts,
            indentPolicy = indentPolicy,
            cancel = cancel,
        )
        firstLine[index] = lineTotal
        segments += CompositeTextLayout.Segment(block.start, block.end, top, layout).also {
            it.trailingBreaks = trailingBreaks
        }
        lineTotal += layout.lineCount
        if (layout.lineCount > 0) {
            val blankLine = lineHeight.roundToInt().coerceAtLeast(1)
            top += layout.getLineBottom(layout.lineCount - 1) +
                ((trailingBreaks - 1).coerceAtLeast(0) * blankLine)
        }
    }

    val segmentOfLine = IntArray(lineTotal)
    for (i in segments.indices) {
        val count = segments[i].layout.lineCount
        for (k in 0 until count) {
            val line = firstLine[i] + k
            if (line < lineTotal) segmentOfLine[line] = i
        }
    }
    return CompositeTextLayout(plain, segments, lineTotal, firstLine, segmentOfLine)
}

private fun buildRoutedBlockLayout(
    slice: CharSequence,
    sliceSpans: List<LayoutSpan>,
    sliceObjects: List<LayoutObject>,
    block: LangBlock,
    plan: BlockLayoutPlan,
    offsetBase: Int,
    paint: TextPaint,
    widthPx: Float,
    fontPx: Float,
    lineHeightPx: Float,
    lineSpacingMultiplier: Float,
    fonts: BlockFontResolver,
    indentPolicy: IndentPolicy,
    cancel: LayoutCancelToken?,
): ReaderTextLayout {
    val face = fonts.face(block.bodyFont)
    val blockTypeface = face.regularTypeface
    when (plan.engine) {
        BlockEngineKind.STATIC -> {
            if (!plan.adaptIndent) {
                return buildStatic(
                    slice, paint, widthPx, lineSpacingMultiplier,
                    headingLike = block.kind.headingLike,
                    justification = plan.staticJustification,
                    alignment = block.alignment,
                    locale = block.textLocale,
                )
            }
            return buildAdaptedBlockLayout(slice, sliceSpans, sliceObjects, fontPx, blockTypeface, offsetBase) { display, _, _ ->
                buildStatic(
                    display, paint, widthPx, lineSpacingMultiplier,
                    headingLike = false,
                    justification = plan.staticJustification,
                    alignment = block.alignment,
                    locale = block.textLocale,
                )
            }
        }

        BlockEngineKind.ENGLISH, BlockEngineKind.MIXED, BlockEngineKind.MULTILINGUAL -> Unit
    }

    val sliceText = slice.toString()
    val localBlock = block.copy(
        route = if (plan.engine == BlockEngineKind.MIXED) LanguageRoute.ZH_HANS else block.route,
        start = 0,
        end = sliceText.length,
        softBreakOffsets = block.softBreakOffsets.mapNotNull { offset ->
            (offset - offsetBase).takeIf { it in 1 until sliceText.length }
        },
    )
    val effectiveIndentPolicy = indentPolicy.copy(preformatted = localBlock.preformatted)
    val outcome = EnglishLayoutEngine(
        text = sliceText,
        block = localBlock,
        offsetBase = offsetBase,
        paint = paint,
        widthPx = widthPx,
        fontPx = fontPx,
        lineHeightPx = lineHeightPx,
        typeface = blockTypeface,
        textSpans = sliceSpans,
        inlineObjects = sliceObjects,
        policy = effectiveIndentPolicy,
        cancel = cancel,
        face = face,
    ).layout()
    if (outcome is EnglishLayoutOutcome.Success) return outcome.layout
    // 预检/预算/能力失败：整段回退 StaticLayout，缩进仍由段内适配器承担。
    return buildAdaptedBlockLayout(slice, sliceSpans, sliceObjects, fontPx, blockTypeface, offsetBase) { display, _, _ ->
        buildStatic(
            display, paint, widthPx, lineSpacingMultiplier,
            headingLike = false,
            justification = if (block.multilingual) StaticJustificationPolicy.SYSTEM_INTER_WORD
                else StaticJustificationPolicy.NONE,
            alignment = block.alignment,
            locale = block.textLocale,
        )
    }
}

/** 只在一个块内展开显示层缩进，并把坐标映回块内原文。 */
private fun buildAdaptedBlockLayout(
    slice: CharSequence,
    sliceSpans: List<LayoutSpan>,
    sliceObjects: List<LayoutObject>,
    fontPx: Float,
    typeface: Typeface,
    /** 本块在整章里的坐标起点。 */
    offsetBase: Int,
    inner: (CharSequence, List<LayoutSpan>, List<LayoutObject>) -> ReaderTextLayout,
): ReaderTextLayout {
    val spanned = slice as? Spanned
        ?: return inner(slice, sliceSpans, sliceObjects)
    val softMarkers = spanned.getSpans(0, slice.length, SoftBreakIndentSpan::class.java)
    val paragraphMarkers = spanned.getSpans(0, slice.length, ParagraphIndentSpan::class.java)
    val insertions = softMarkers.map { spanned.getSpanEnd(it) } +
        paragraphMarkers.map { spanned.getSpanStart(it) }
    if (insertions.isEmpty()) return inner(slice, sliceSpans, sliceObjects)
    val sourceText = slice.toString()
    val adapted = LegacyIndentAdapter.adapt(
        sourceText = sourceText,
        spanned = spanned,
        insertions = insertions,
        fontPx = fontPx,
        typeface = typeface,
        textSpans = sliceSpans,
        inlineObjects = sliceObjects,
        blocks = emptyList(),
    ) ?: return inner(slice, sliceSpans, sliceObjects)
    return IndentedReaderLayout(sourceText, inner(adapted.display, adapted.spans, adapted.objects), adapted.map, offsetBase)
}

internal enum class StaticJustificationPolicy {
    NONE,
    SYSTEM_INTER_WORD,
}

private fun buildStatic(
    text: CharSequence,
    paint: TextPaint,
    widthPx: Float,
    lineSpacingMultiplier: Float,
    headingLike: Boolean,
    justification: StaticJustificationPolicy,
    alignment: ReaderBlockAlign = ReaderBlockAlign.DEFAULT,
    locale: java.util.Locale?,
): StaticTextLayout {
    val languagePaint = locale?.let { TextPaint(paint).apply { textLocale = it } } ?: paint
    val direction = when {
        locale == null -> null // 中英文保留原有系统路径
        android.text.TextUtils.getLayoutDirectionFromLocale(locale) == android.view.View.LAYOUT_DIRECTION_RTL ->
            TextDirectionHeuristics.FIRSTSTRONG_RTL
        else -> TextDirectionHeuristics.FIRSTSTRONG_LTR
    }
    val rtl = direction?.isRtl(text, 0, text.length) == true
    val builder = StaticLayout.Builder
        .obtain(text, 0, text.length, languagePaint, widthPx.toInt())
        // Author alignment is measured by StaticLayout itself, so hit testing shares its geometry.
        .setAlignment(when (alignment) {
            ReaderBlockAlign.RIGHT -> if (rtl) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_OPPOSITE
            ReaderBlockAlign.LEFT -> if (rtl) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL
            ReaderBlockAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
            ReaderBlockAlign.DEFAULT, ReaderBlockAlign.JUSTIFY -> Layout.Alignment.ALIGN_NORMAL
        })
        .setIncludePad(false)
        // 标题平衡行长。保留中英文原有的系统连字符配置，其他语种回退时只用系统自然断点。
        .setBreakStrategy(
            if (headingLike) Layout.BREAK_STRATEGY_BALANCED else Layout.BREAK_STRATEGY_HIGH_QUALITY,
        )
        .setHyphenationFrequency(
            if (locale == null) Layout.HYPHENATION_FREQUENCY_FULL else Layout.HYPHENATION_FREQUENCY_NONE,
        )
        .setJustificationMode(
            when (justification) {
                StaticJustificationPolicy.NONE -> Layout.JUSTIFICATION_MODE_NONE
                StaticJustificationPolicy.SYSTEM_INTER_WORD -> Layout.JUSTIFICATION_MODE_INTER_WORD
            },
        )
        // includePad=false 之后必须给非零 multiplier，否则行间会挤到基线相贴。
        .setLineSpacing(0f, lineSpacingMultiplier)
    if (direction != null) {
        builder.setTextDirection(direction)
        if (Build.VERSION.SDK_INT >= 28) builder.setUseLineSpacingFromFallbacks(true)
    } else if (alignment != ReaderBlockAlign.DEFAULT) builder.setTextDirection(TextDirectionHeuristics.LTR)
    return StaticTextLayout(text.toString(), builder.build(), alignment)
}

/** 把整章坐标的样式区间裁到 `[start, end)` 并平移成段内坐标。 */
private fun clipSpans(spans: List<LayoutSpan>, start: Int, end: Int): List<LayoutSpan> {
    if (spans.isEmpty()) return spans
    val out = ArrayList<LayoutSpan>(spans.size)
    for (span in spans) {
        val s = maxOf(span.range.start, start)
        val e = minOf(span.range.end, end)
        if (s >= e) continue
        out += LayoutSpan(LayoutRange(s - start, e - start), span.style)
    }
    return out
}

/** 把整章坐标的行内对象区间裁到 `[start, end)` 并平移成段内坐标。 */
private fun clipObjects(
    objects: List<LayoutObject>,
    start: Int,
    end: Int,
): List<LayoutObject> {
    if (objects.isEmpty()) return objects
    val out = ArrayList<LayoutObject>(objects.size)
    for (obj in objects) {
        val s = maxOf(obj.range.start, start)
        val e = minOf(obj.range.end, end)
        if (s >= e) continue
        out += LayoutObject(
            range = LayoutRange(s - start, e - start),
            advance = obj.advance,
            ascent = obj.ascent,
            descent = obj.descent,
        )
    }
    return out
}
