package org.ao3reader.ui.reader

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import org.ao3reader.core.model.ReaderBlockAlign
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.model.IMAGE_PLACEHOLDER
import org.ao3reader.core.model.IndentPolicy
import org.ao3reader.core.model.LanguageDecision
import org.ao3reader.core.model.LanguageRoute
import org.ao3reader.core.model.LayoutLanguageRouter
import org.ao3reader.core.model.LinkFormat
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.ReaderBodyFont
import org.ao3reader.core.model.ReaderInk
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.TranslationTextColor
import org.ao3reader.core.model.isImageParagraph
import org.ao3reader.ui.common.LinkAppearanceSpan
import org.ao3reader.ui.common.argb
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

internal const val PARAGRAPH_INDENT = "\u3000\u3000"

private const val PARAGRAPH_ID_TITLE = -1

/** 合成半粗的描边宽度，按字号比例给：`strokeWidth = textSize × ratio`。 */
internal object InkStroke {
    @Volatile var ratio: Float = ReaderInk.STANDARD.ratio
}

internal val INK_BUDGET_RATIO: Float = ReaderInk.budgetRatio

internal const val CONTENT_TOP_BREATH_DP = 12f

internal const val CONTENT_BOTTOM_BREATH_SP = 2f

/** 空白纸面提示的字号（sp）。两个视图同一档。 */
internal const val HINT_TEXT_SP = 15f

internal const val HINT_LAYOUT_PENDING = "排版中…"

/** 排版失败时的提示：这句话本身就是"点一下重试"的入口。 */
internal const val HINT_LAYOUT_FAILED = "本章排版失败，点一下重试"

private const val DEFAULT_IMAGE_RATIO = 0.75f

private const val IMAGE_MAX_VIEWPORT_RATIO = 0.9f

private const val IMAGE_STUB_HEIGHT_RATIO = 1.25f
private const val IMAGE_STUB_WIDTH_RATIO = 1.45f

internal enum class ColorRole { Body, Translation, Explicit }

internal class ReaderPalette(
    @Volatile var body: Int,
    @Volatile var translation: Int,
) {
    fun resolve(role: ColorRole, explicit: Int): Int = when (role) {
        ColorRole.Body -> body
        ColorRole.Translation -> translation
        ColorRole.Explicit -> explicit
    }

    fun resolveRun(run: StyleRun?, fallback: Int): Int =
        if (run == null) fallback else resolve(run.role, run.color)
}

internal data class StyleRun(
    val start: Int,
    val end: Int,
    val scale: Float,
    val weight: Weight,
    val color: Int,
    val italic: Boolean = false,
    val role: ColorRole = ColorRole.Explicit,
    val font: ReaderBodyFont = ReaderBodyFont.SYSTEM,
    val textLocale: Locale? = null,
)

internal fun bodyFontScript(decision: LanguageDecision): BodyFontScript {
    val tag = decision.normalizedTag?.let(LayoutLanguageRouter::normalizeTag)
    if (tag != null) {
        return when (Locale.forLanguageTag(tag).language.lowercase(Locale.ROOT)) {
            "zh" -> BodyFontScript.CHINESE
            "en" -> BodyFontScript.LATIN
            else -> BodyFontScript.SYSTEM
        }
    }
    return when (decision.route) {
        LanguageRoute.ZH_HANS -> BodyFontScript.CHINESE
        LanguageRoute.EN -> BodyFontScript.LATIN
        LanguageRoute.OTHER, LanguageRoute.UNKNOWN -> BodyFontScript.SYSTEM
    }
}

internal fun bodyFontFor(
    decision: LanguageDecision,
    kind: BlockKind,
    chineseFont: ReaderBodyFont,
    englishFont: ReaderBodyFont,
): ReaderBodyFont {
    if (kind != BlockKind.Body) return ReaderBodyFont.SYSTEM
    return when (bodyFontScript(decision)) {
        BodyFontScript.CHINESE -> chineseFont
        BodyFontScript.LATIN -> englishFont
        BodyFontScript.SYSTEM -> ReaderBodyFont.SYSTEM
    }
}

internal class SemiBoldSpan : CharacterStyle() {
    override fun updateDrawState(tp: TextPaint) {
        tp.style = Paint.Style.FILL_AND_STROKE
        tp.strokeWidth = tp.textSize * InkStroke.ratio
        tp.strokeJoin = Paint.Join.ROUND
    }
}

internal class ImageBox(val width: Int, val height: Int, val clamped: Boolean)

internal class ImageRequest(val path: String, val width: Int)

internal data class BuiltText(
    val text: SpannableStringBuilder,
    val ranges: List<IntRange>,
    /** 原文正文的闭区间，划线偏移以缩进后的正文起点为基准。 */
    val originalRanges: List<IntRange>,
    val paragraphs: List<String>,
    val originalParagraphs: List<String> = paragraphs,
    val styles: List<StyleRun>,
    val objects: List<LayoutObject>,
    val imageSlots: List<ImageSlot>,
    val palette: ReaderPalette,
    val indentPolicy: IndentPolicy,
    val blocks: List<LangBlock>,
    val imageClamped: Boolean = false,
    val pendingImages: List<ImageRequest> = emptyList(),
    val contentSpans: List<ReaderContentSpan> = emptyList(),
    val displayIsTranslation: Boolean = false,
    val links: List<ResolvedLink> = emptyList(),
    val paragraphLinks: List<List<LinkFormat>> = emptyList(),
    val fonts: ReaderFontSet = ReaderFontSet.SYSTEM,
)

internal class SpanRange(val from: Int, val to: Int)

/** 一条落在排版串上的链接区间 `[from, to)`。 */
internal data class ResolvedLink(
    val from: Int,
    val to: Int,
    val target: String,
    val kind: LinkKind,
)

internal val LINK_DAY = 0xFF1F4E79.toInt()

internal class ResolvedMark(
    val from: Int,
    val to: Int,
    val color: Int,
    val strokePx: Float,
    val id: Long?,
    val tickStart: Boolean = false,
    val tickEnd: Boolean = false,
    var line0: Int = -1,
    var line1: Int = -1,
)

internal class TextSource(
    val chapter: Chapter,
    val images: Map<Int, ChapterImage>,
    val translations: Map<String, ParagraphTranslation>,
    val translationEnabled: Boolean,
    val isChinese: Boolean,
    val preserveStyles: Boolean = true,
    /** 首行缩进开关（保留布尔入口兼容旧调用）；实际排版读 [indentPolicy]。 */
    val paragraphIndent: Boolean = true,
    val indentPolicy: IndentPolicy = IndentPolicy.fromReaderSetting(paragraphIndent),
    val translationColor: TranslationTextColor = TranslationTextColor.GRAY,
    val bodyTextColor: TranslationTextColor = TranslationTextColor.GRAY,
    val translationDisplay: TranslationDisplayMode = TranslationDisplayMode.STACKED,
    /** 作品级语言的规范化标签，未标注时为 null。 */
    val documentLanguageTag: String? = null,
    val translationLanguageTag: String? = null,
    val chineseFont: ReaderBodyFont = ReaderBodyFont.SYSTEM,
    /** 英文正文字体选择。只作用于英文正文类块；其他语言 / 无法确定的语言始终系统默认。 */
    val englishFont: ReaderBodyFont = ReaderBodyFont.SYSTEM,
    val fonts: ReaderFontSet = ReaderFontSet.SYSTEM,
    val slice: ChapterSlice? = null,
)

/** 译文块索引：`translated = true` 的 [ReaderContentSpan] 预索引，O(1) 定位译文块。 */
internal class TranslatedSpanIndex private constructor(
    private val byKey: Map<String, ReaderContentSpan>,
    private val byParagraph: Map<Int, ReaderContentSpan>,
    private val ordered: List<ReaderContentSpan>,
) {
    val isEmpty: Boolean get() = ordered.isEmpty()

    fun find(key: String, paragraphIndex: Int): ReaderContentSpan? {
        if (key.isNotEmpty()) {
            byKey[key]?.let { return it }
        }
        return byParagraph[paragraphIndex]
    }

    fun keyOfParagraph(paragraphIndex: Int): String = byParagraph[paragraphIndex]?.key.orEmpty()

    fun lengthOf(span: ReaderContentSpan): Int = (span.end - span.start).coerceAtLeast(0)

    /** 该段当前显示的译文文本；无译文块返回 null（调用方回退原文）。 */
    fun textOfParagraph(text: CharSequence, paragraphIndex: Int): String? {
        val span = byParagraph[paragraphIndex] ?: return null
        return text.subSequence(span.start, span.end).toString()
    }

    fun pointAt(offset: Int): SelectionPoint? {
        if (ordered.isEmpty()) return null
        val first = ordered.first()
        if (offset <= first.start) {
            val paragraph = contentKeyParagraph(first.key) ?: return null
            return SelectionPoint(paragraph, 0)
        }
        var lo = 0
        var hi = ordered.lastIndex
        var best = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (ordered[mid].start <= offset) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        val span = ordered[best]
        val paragraph = contentKeyParagraph(span.key) ?: return null
        return SelectionPoint(paragraph, (offset - span.start).coerceIn(0, lengthOf(span)))
    }

    companion object {
        val EMPTY = TranslatedSpanIndex(emptyMap(), emptyMap(), emptyList())

        fun of(contentSpans: List<ReaderContentSpan>): TranslatedSpanIndex {
            var spans: ArrayList<ReaderContentSpan>? = null
            for (span in contentSpans) {
                if (!span.translated) continue
                val list = spans ?: ArrayList<ReaderContentSpan>().also { spans = it }
                list += span
            }
            val sorted = spans ?: return EMPTY
            sorted.sortBy { it.start }
            val byKey = HashMap<String, ReaderContentSpan>(sorted.size * 2)
            val byParagraph = HashMap<Int, ReaderContentSpan>(sorted.size * 2)
            for (span in sorted) {
                byKey[span.key] = span
                val paragraph = contentKeyParagraph(span.key) ?: continue
                if (!byParagraph.containsKey(paragraph)) byParagraph[paragraph] = span
            }
            return TranslatedSpanIndex(byKey, byParagraph, sorted)
        }
    }
}

internal object ReaderTextComposer {

    fun build(
        source: TextSource,
        contentWidth: Int,
        contentHeight: Int,
        textSizePx: Int,
    ): BuiltText {
        val chapter = source.chapter
        val slice = source.slice
        val includeTitle = slice == null || slice.includesTitle
        val includeSummary = slice == null || slice.includesSummary
        val includeNotes = slice == null || slice.includesNotes
        val includeEndNotes = slice == null || slice.includesEndNotes
        val includeAfterword = slice == null || slice.includesAfterword
        val bodyParts: List<SliceParagraph> = slice?.parts
            ?: chapter.paragraphs.indices.map { index ->
                val text = chapter.paragraphs[index].trim()
                SliceParagraph(index, 0, text.length)
            }
        val bodyParagraphs = ArrayList<String>(bodyParts.size)
        val rendered = ArrayList<String>(bodyParts.size)
        val builder = SpannableStringBuilder()
        val ranges = mutableListOf<IntRange>()
        val originalRanges = mutableListOf<IntRange>()
        val contentSpans = mutableListOf<ReaderContentSpan>()
        val links = mutableListOf<ResolvedLink>()
        val paragraphLinks = ArrayList<List<LinkFormat>>(bodyParts.size)
        val bodies = bodyParagraphs
        val styles = mutableListOf<StyleRun>()
        val objects = mutableListOf<LayoutObject>()
        val imageSlots = mutableListOf<ImageSlot>()
        val blocks = mutableListOf<LangBlock>()
        val pendingImages = mutableListOf<ImageRequest>()
        var imageClamped = false
        val normalColor = Color.BLACK
        val mutedColor = Color.DKGRAY
        val translatedColor = source.translationColor.argb()
        val bodyColor = source.bodyTextColor.argb()
        val palette = ReaderPalette(bodyColor, translatedColor)
        // 链接的色与下划线：逐簇绘制用画笔，静态排版靠 span（两条路径共用同一个颜色）。
        val linkColor = LINK_DAY
        val fonts = source.fonts

        val workDecision = LayoutLanguageRouter.decideForWork(source.documentLanguageTag)

        val targetDecision = LayoutLanguageRouter.decideTranslation(
            targetTag = org.ao3reader.core.model.TranslationLanguage.normalizeTarget(source.translationLanguageTag),
        )

        fun generatedDecision(value: CharSequence): LanguageDecision =
            LayoutLanguageRouter.decideGenerated(if (source.isChinese) "zh-Hans" else "en", value)

        fun fontFor(decision: LanguageDecision, kind: BlockKind): ReaderBodyFont =
            bodyFontFor(decision, kind, source.chineseFont, source.englishFont)

        fun runSpan(run: StyleRun): ReaderRunSpan = ReaderRunSpan(run, palette, fonts.face(run.font))

        fun applyBodyFont(start: Int, end: Int, font: ReaderBodyFont) {
            if (font == ReaderBodyFont.SYSTEM || end <= start) return
            builder.setSpan(BodyFontSpan(fonts.face(font)), start, end, SPAN_FLAGS)
        }

        fun softBreakOffsets(value: String, base: Int, explicit: List<Int>?): List<Int> {
            val candidates = explicit ?: value.indices.filter { value[it] == '\n' }
            return candidates.filter { it in value.indices && value[it] == '\n' }.map { base + it }
        }

        /** 唯一的块级首行缩进判定；显示标记和英文几何缩进必须消费同一个结果。 */
        fun shouldIndentFirstLine(
            kind: BlockKind,
            alignment: ReaderBlockAlign,
            preformatted: Boolean,
        ): Boolean = source.indentPolicy.paragraphFirstLine &&
            alignment == ReaderBlockAlign.DEFAULT &&
            !kind.headingLike &&
            !preformatted

        fun addBlock(
            start: Int,
            end: Int,
            decision: LanguageDecision,
            kind: BlockKind,
            alignment: ReaderBlockAlign,
            paragraphId: Int,
            preformatted: Boolean = false,
            softBreaks: List<Int> = emptyList(),
            indentFirstLine: Boolean = false,
            continues: Boolean = false,
            resumed: Boolean = false,
        ) {
            val block = LangBlock(
                start = start,
                end = end,
                route = decision.route,
                languageTag = decision.normalizedTag,
                languageEvidence = decision.evidence,
                paragraphId = paragraphId,
                kind = kind,
                alignment = alignment,
                preformatted = preformatted,
                indentFirstLine = indentFirstLine,
                softBreakOffsets = softBreaks,
                bodyFont = fontFor(decision, kind),
                continues = continues,
                resumed = resumed,
            )
            blocks += block
            block.textLocale?.let { locale ->
                builder.setSpan(android.text.style.LocaleSpan(locale), start, end, SPAN_FLAGS)
                for (i in styles.indices.reversed()) {
                    val run = styles[i]
                    if (run.start < start) break
                    styles[i] = run.copy(textLocale = locale)
                }
            }
        }

        fun markLink(from: Int, to: Int) {
            if (to > from) builder.setSpan(LinkAppearanceSpan(linkColor), from, to, SPAN_FLAGS)
        }

        fun appendHeading(value: String, kind: BlockKind) {
            val start = builder.length
            builder.append(value.trim())
            if (builder.length > start) {
                val scale = ReaderType.scaleOf(kind)
                val weight = ReaderType.weightOf(kind)
                builder.setSpan(RelativeSizeSpan(scale), start, builder.length, SPAN_FLAGS)
                when (weight) {
                    Weight.Bold -> builder.setSpan(StyleSpan(Typeface.BOLD), start, builder.length, SPAN_FLAGS)
                    Weight.SemiBold -> builder.setSpan(SemiBoldSpan(), start, builder.length, SPAN_FLAGS)
                    Weight.Regular -> Unit
                }
                builder.setSpan(ForegroundColorSpan(normalColor), start, builder.length, SPAN_FLAGS)
                styles += StyleRun(start, builder.length, scale, weight, normalColor)
            }
            builder.append("\n\n")
        }

        fun block(
            start: Int,
            value: CharSequence,
            kind: BlockKind,
            alignment: ReaderBlockAlign = ReaderBlockAlign.DEFAULT,
            decision: LanguageDecision = workDecision,
            paragraphId: Int = LangBlock.NO_PARAGRAPH,
            preformatted: Boolean = false,
            softBreaks: List<Int> = emptyList(),
        ) {
            addBlock(start, builder.length, decision, kind, alignment, paragraphId, preformatted, softBreaks)
        }

        fun appendSectionParagraphs(
            paragraphs: List<String>,
            translations: List<String?> = emptyList(),
            keyPrefix: String,
            noteLinks: List<List<LinkFormat>> = emptyList(),
            sectionFormats: List<org.ao3reader.core.model.ParagraphFormat> = emptyList(),
            paragraphIdBase: Int = LangBlock.NO_PARAGRAPH,
        ) {
            val hasMatchingFormats = sectionFormats.size == paragraphs.size
            paragraphs.forEachIndexed { index, paragraph ->
                val paragraphId = if (paragraphIdBase == LangBlock.NO_PARAGRAPH) LangBlock.NO_PARAGRAPH else paragraphIdBase - index
                val translated = translations.getOrNull(index)
                val replace = source.translationEnabled &&
                    source.translationDisplay == TranslationDisplayMode.REPLACE &&
                    !translated.isNullOrBlank()
                val rawText = paragraph.trim()
                if (rawText.isEmpty() && (!replace || translated.isNullOrBlank())) return@forEachIndexed
                // 注释里的图片占位段：与正文同款 ImageBlockSpan，映射 key 用 section 负数编码。
                if (rawText.isImageParagraph()) {
                    val image = source.images[sectionImageKey(keyPrefix, index)] ?: ChapterImage(null, 0, 0)
                    val box = imageBlockSize(image, contentWidth, contentHeight)
                    if (box.clamped) imageClamped = true
                    val targetWidth = box.width
                    val targetHeight = box.height
                    if (image.path != null && ReaderImageCache.peek(image.path, targetWidth) == null) {
                        pendingImages += ImageRequest(image.path, targetWidth)
                    }
                    val imgStart = builder.length
                    builder.append(IMAGE_PLACEHOLDER)
                    val blockSpan = ImageBlockSpan(image.path, targetWidth, targetHeight, contentWidth)
                    builder.setSpan(blockSpan, imgStart, builder.length, SPAN_FLAGS)
                    imageSlots += ImageSlot(imgStart, builder.length, blockSpan)
                    objects += LayoutObject(
                        range = LayoutRange(imgStart, builder.length),
                        advance = targetWidth.toFloat(),
                        ascent = targetHeight.toFloat(),
                        descent = 0f,
                    )
                    bodies += rawText
                    rendered += rawText
                    paragraphLinks.add(emptyList())
                    contentSpans += ReaderContentSpan("${chapter.index}:$keyPrefix:$index", imgStart, imgStart + 1)
                    originalRanges += imgStart..imgStart
                    ranges += imgStart..builder.length
                    builder.append("\n\n")
                    addBlock(
                        imgStart, builder.length, workDecision,
                        BlockKind.Body, ReaderBlockAlign.DEFAULT, paragraphId,
                    )
                    return@forEachIndexed
                }
                val format = if (hasMatchingFormats) sectionFormats.getOrNull(index) else null
                val preserved = if (source.preserveStyles) format else null
                val alignment = if (source.preserveStyles && hasMatchingFormats) {
                    format?.alignment ?: ReaderBlockAlign.DEFAULT
                } else {
                    ReaderBlockAlign.DEFAULT
                }
                val kind = when (preserved?.headingLevel) {
                    1 -> BlockKind.Heading1; 2 -> BlockKind.Heading2; 3 -> BlockKind.Heading3
                    4 -> BlockKind.Heading4; 5 -> BlockKind.Heading5; 6 -> BlockKind.Heading6
                    else -> BlockKind.Body
                }
                val preformatted = format?.preformatted == true
                val indentFirstLine = shouldIndentFirstLine(kind, alignment, preformatted)

                if (replace) {
                    val start = builder.length
                    val replacedText = translated!!.trim()
                    if (indentFirstLine) markParagraphIndent(builder, builder.length)
                    val textStart = builder.length
                    builder.append(replacedText)
                    if (indentFirstLine) {
                        markSoftBreaks(builder, textStart, replacedText, null, source.indentPolicy.softBreakContinuation)
                    }
                    contentSpans += ReaderContentSpan(
                        "${chapter.index}:$keyPrefix:$index",
                        textStart,
                        builder.length,
                        true,
                        rawText.length,
                    )
                    val fontScale = if (kind.headingLike) ReaderType.scaleOf(kind) else ReaderType.MUTED
                    val baseRole = ColorRole.Explicit
                    val color = if (kind.headingLike) normalColor else mutedColor
                    val weight = if (kind.headingLike) Weight.Bold else Weight.SemiBold
                    val replacedFont = fontFor(targetDecision, kind)
                    val run = StyleRun(
                        start, builder.length, fontScale, weight, color,
                        role = baseRole, font = replacedFont,
                    )
                    styles += run
                    builder.setSpan(runSpan(run), start, builder.length, SPAN_FLAGS)
                    builder.append("\n\n")
                    addBlock(
                        start, builder.length,
                        targetDecision,
                        kind, alignment, paragraphId,
                        preformatted = preformatted,
                        softBreaks = softBreakOffsets(replacedText, textStart, null),
                        indentFirstLine = indentFirstLine,
                    )
                    return@forEachIndexed
                }

                val start = builder.length
                if (indentFirstLine) markParagraphIndent(builder, builder.length)
                val sourceStart = builder.length
                builder.append(rawText)
                contentSpans += ReaderContentSpan("${chapter.index}:$keyPrefix:$index", sourceStart, builder.length)
                val rawLinks = format?.links?.takeIf { it.isNotEmpty() } ?: noteLinks.getOrNull(index).orEmpty()
                rawLinks.forEach { link ->
                    val a = link.start.coerceIn(0, rawText.length)
                    val b = link.end.coerceIn(a, rawText.length)
                    if (b > a && rawText.substring(a, b).isNotBlank()) {
                        val from = sourceStart + a
                        val to = sourceStart + b
                        links += ResolvedLink(from, to, link.target, link.kind)
                        markLink(from, to)
                    }
                }
                val fontScale = if (kind.headingLike) ReaderType.scaleOf(kind) else ReaderType.MUTED
                val baseRole = ColorRole.Explicit
                val baseColor = if (kind.headingLike) normalColor else mutedColor
                val baseFallback = baseColor
                val sourceFont = fontFor(workDecision, kind)
                val inline = preserved?.runs.orEmpty()
                    .filter { it.start >= 0 && it.end <= rawText.length && it.end > it.start }
                var cursor = 0
                fun style(
                    a: Int,
                    b: Int,
                    scale: Float,
                    weight: Weight,
                    color: Int,
                    italic: Boolean = false,
                    role: ColorRole = ColorRole.Body,
                ) {
                    if (a >= b) return
                    val run = StyleRun(
                        sourceStart + a, sourceStart + b, scale, weight, color, italic, role,
                        font = sourceFont,
                    )
                    styles += run
                    builder.setSpan(runSpan(run), run.start, run.end, SPAN_FLAGS)
                }
                for (r in inline) {
                    if (r.start < cursor) continue
                    style(
                        cursor, r.start, fontScale,
                        if (kind.headingLike) Weight.Bold else Weight.SemiBold,
                        baseColor, role = baseRole,
                    )
                    val authorColor = r.color
                    val resolved = readableSourceColor(authorColor, baseFallback)
                    val explicit = authorColor != null && resolved == authorColor
                    style(
                        r.start, r.end, (fontScale * r.scale).coerceIn(.5f, 3f),
                        if (r.bold || kind.headingLike) Weight.Bold else Weight.SemiBold,
                        if (explicit) resolved else baseColor, r.italic,
                        role = if (explicit) ColorRole.Explicit else baseRole,
                    )
                    cursor = r.end
                }
                style(
                    cursor, rawText.length, fontScale,
                    if (kind.headingLike) Weight.Bold else Weight.SemiBold,
                    baseColor, role = baseRole,
                )
                if (indentFirstLine) {
                    markSoftBreaks(builder, sourceStart, rawText, format?.softBreaks, source.indentPolicy.softBreakContinuation)
                }
                val sourceSoftBreaks = softBreakOffsets(rawText, sourceStart, format?.softBreaks)
                builder.append("\n\n")
                addBlock(
                    start, builder.length,
                    workDecision,
                    kind, alignment, paragraphId,
                    preformatted = preformatted,
                    softBreaks = sourceSoftBreaks,
                    indentFirstLine = indentFirstLine,
                )

                if (source.translationEnabled && !translated.isNullOrBlank()) {
                    val translatedStart = builder.length
                    val translatedText = translated.trim()
                    if (indentFirstLine) markParagraphIndent(builder, builder.length)
                    val translatedTextStart = builder.length
                    builder.append(translatedText)
                    if (indentFirstLine) {
                        markSoftBreaks(builder, translatedTextStart, translatedText, null, source.indentPolicy.softBreakContinuation)
                    }
                    contentSpans += ReaderContentSpan(
                        "${chapter.index}:$keyPrefix:$index",
                        translatedTextStart,
                        builder.length,
                        true,
                    )
                    builder.setSpan(RoleColorSpan(palette, ColorRole.Translation), translatedStart, builder.length, SPAN_FLAGS)
                    val translatedFont = fontFor(targetDecision, kind)
                    if (kind.headingLike) {
                        val translationRun = StyleRun(
                            translatedStart, builder.length, fontScale, Weight.Bold, 0,
                            role = ColorRole.Translation, font = translatedFont,
                        )
                        styles += translationRun
                        builder.setSpan(runSpan(translationRun), translatedStart, builder.length, SPAN_FLAGS)
                    } else {
                        builder.setSpan(SemiBoldSpan(), translatedStart, builder.length, SPAN_FLAGS)
                        applyBodyFont(translatedStart, builder.length, translatedFont)
                        styles += StyleRun(
                            translatedStart,
                            builder.length,
                            ReaderType.MUTED,
                            Weight.SemiBold,
                            0,
                            role = ColorRole.Translation,
                            font = translatedFont,
                        )
                    }
                    builder.append("\n\n")
                    addBlock(
                        translatedStart, builder.length,
                        targetDecision,
                        kind, alignment, paragraphId,
                        preformatted = preformatted,
                        softBreaks = softBreakOffsets(translatedText, translatedTextStart, null),
                        indentFirstLine = indentFirstLine,
                    )
                }
            }
        }

        if (includeTitle) {
        val translatedTitle = source.translations["${chapter.index}:title"]?.text
        val replaceTitle = source.translationEnabled &&
            source.translationDisplay == TranslationDisplayMode.REPLACE &&
            !translatedTitle.isNullOrBlank()
        val titleText = if (replaceTitle) {
            translatedTitle.trim()
        } else {
            chapter.title.ifBlank {
                if (source.isChinese) "第 ${chapter.index + 1} 章" else "Chapter ${chapter.index + 1}"
            }
        }
        val titleAlignment = if (source.preserveStyles && chapter.title.isNotBlank()) chapter.titleAlignment else ReaderBlockAlign.DEFAULT
        val titleStart = builder.length
        appendHeading(titleText, BlockKind.ChapterTitle)
        contentSpans += ReaderContentSpan("${chapter.index}:title", titleStart, titleStart + titleText.trim().length, replaceTitle, if (replaceTitle) chapter.title.trim().length else null)
        val titleDecision = when {
            replaceTitle -> targetDecision
            chapter.title.isBlank() -> generatedDecision(titleText)
            else -> workDecision
        }
        block(titleStart, titleText, BlockKind.ChapterTitle, titleAlignment, titleDecision, PARAGRAPH_ID_TITLE)
        if (source.translationEnabled && !replaceTitle && !translatedTitle.isNullOrBlank()) {
            val start = builder.length
            builder.append(translatedTitle.trim())
            val end = builder.length
            contentSpans += ReaderContentSpan("${chapter.index}:title", start, end, true)
            builder.setSpan(RoleColorSpan(palette, ColorRole.Translation), start, end, SPAN_FLAGS)
            builder.setSpan(RelativeSizeSpan(ReaderType.scaleOf(BlockKind.ChapterTitle)), start, end, SPAN_FLAGS)
            builder.setSpan(StyleSpan(Typeface.BOLD), start, end, SPAN_FLAGS)
            styles += StyleRun(
                start, end,
                ReaderType.scaleOf(BlockKind.ChapterTitle),
                ReaderType.weightOf(BlockKind.ChapterTitle),
                0,
                role = ColorRole.Translation,
            )
            builder.append("\n\n")
            addBlock(
                start, builder.length, targetDecision,
                BlockKind.ChapterTitle, titleAlignment, PARAGRAPH_ID_TITLE,
            )
        }
        }
        if (includeSummary && chapter.chapterSummary.isNotBlank()) {
            val label = if (source.isChinese) "章节摘要" else "Chapter Summary"
            val labelStart = builder.length
            appendHeading(label, BlockKind.SectionLabel)
            block(labelStart, label, BlockKind.SectionLabel, decision = generatedDecision(label))
            appendSectionParagraphs(
                chapter.summaryParagraphs,
                chapter.summaryParagraphs.indices.map {
                    source.translations["${chapter.index}:summary:$it"]?.text
                },
                keyPrefix = "summary",
                noteLinks = chapter.summaryLinks,
                sectionFormats = chapter.summaryFormatting,
                paragraphIdBase = -10_000,
            )
        }
        if (includeNotes && chapter.notes.isNotBlank()) {
            val label = if (source.isChinese) "作者注释" else "Chapter Notes"
            val labelStart = builder.length
            appendHeading(label, BlockKind.SectionLabel)
            block(labelStart, label, BlockKind.SectionLabel, decision = generatedDecision(label))
            appendSectionParagraphs(
                chapter.notesParagraphs,
                chapter.notesParagraphs.indices.map {
                    source.translations["${chapter.index}:note:$it"]?.text
                },
                keyPrefix = "note",
                noteLinks = chapter.noteLinks,
                sectionFormats = chapter.noteFormatting,
                paragraphIdBase = -20_000,
            )
        }

        /** 片段内的链接：裁剪到本片段覆盖的段落区间，并换算成片段内偏移。 */
        fun clippedLinks(links: List<LinkFormat>, part: SliceParagraph, partial: Boolean): List<LinkFormat> {
            if (!partial) return links
            return links.mapNotNull { link ->
                val a = maxOf(link.start, part.start)
                val b = minOf(link.end, part.end)
                if (b > a) LinkFormat(a - part.start, b - part.start, link.target, link.kind) else null
            }
        }
        fun clippedRuns(runs: List<org.ao3reader.core.model.InlineFormat>, part: SliceParagraph, partial: Boolean): List<org.ao3reader.core.model.InlineFormat> {
            if (!partial) return runs
            return runs.mapNotNull { run ->
                val a = maxOf(run.start, part.start)
                val b = minOf(run.end, part.end)
                if (b > a) run.copy(start = a - part.start, end = b - part.start) else null
            }
        }

        bodyParts.forEachIndexed { localIndex, part ->
            val index = part.paragraphIndex
            val fullText = chapter.paragraphs.getOrNull(index)?.trim().orEmpty()
            val continues = part.end < fullText.length && fullText.getOrNull(part.end - 1) != '\n' &&
                fullText.getOrNull(part.end) != '\n'
            val resumed = part.start > 0 && fullText.getOrNull(part.start - 1) != '\n'
            val partial = part.start > 0 || part.end < fullText.length
            val safeStart = part.start.coerceIn(0, fullText.length)
            val safeEnd = part.end.coerceIn(safeStart, fullText.length)
            val start = builder.length
            val body = if (partial) fullText.substring(safeStart, safeEnd) else fullText
            val contentKey = if (partial) "${chapter.index}:$index@${part.start}-${part.end}" else "${chapter.index}:$index"

            if (!partial && body.isImageParagraph()) {
                val image = source.images[index] ?: ChapterImage(null, 0, 0)
                val box = imageBlockSize(image, contentWidth, contentHeight)
                if (box.clamped) imageClamped = true
                val targetWidth = box.width
                val targetHeight = box.height
                if (image.path != null && ReaderImageCache.peek(image.path, targetWidth) == null) {
                    pendingImages += ImageRequest(image.path, targetWidth)
                }
                builder.append(IMAGE_PLACEHOLDER)
                val blockSpan =
                    ImageBlockSpan(image.path, targetWidth, targetHeight, contentWidth)
                builder.setSpan(blockSpan, start, builder.length, SPAN_FLAGS)
                imageSlots += ImageSlot(start, builder.length, blockSpan)
                objects += LayoutObject(
                    range = LayoutRange(start, builder.length),
                    advance = targetWidth.toFloat(),
                    ascent = targetHeight.toFloat(),
                    descent = 0f,
                )
                bodies += body
                rendered += body
                paragraphLinks.add(emptyList())
                contentSpans += ReaderContentSpan(contentKey, start, start + 1)
                originalRanges += start..start
                ranges += start..builder.length
                builder.append("\n\n")
                addBlock(
                    start, builder.length, workDecision,
                    BlockKind.Body, ReaderBlockAlign.DEFAULT, index,
                )
                return@forEachIndexed
            }

            val format = chapter.formatting.getOrNull(index)
            val preserved = if (source.preserveStyles) format else null
            // 仅在段落索引匹配时应用作者指定的对齐方式。
            val alignment = if (source.preserveStyles && chapter.formatting.size == chapter.paragraphs.size) format?.alignment ?: ReaderBlockAlign.DEFAULT else ReaderBlockAlign.DEFAULT
            val kind = when (preserved?.headingLevel) {
                1 -> BlockKind.Heading1; 2 -> BlockKind.Heading2; 3 -> BlockKind.Heading3
                4 -> BlockKind.Heading4; 5 -> BlockKind.Heading5; 6 -> BlockKind.Heading6
                else -> BlockKind.Body
            }
            val translation = source.translations[contentKey]?.text
            val replace = source.translationEnabled &&
                source.translationDisplay == TranslationDisplayMode.REPLACE &&
                !translation.isNullOrBlank()
            val preformatted = format?.preformatted == true
            val indentFirstLine = shouldIndentFirstLine(kind, alignment, preformatted)
            if (replace) {
                val start = builder.length
                val replacedText = translation.trim()
                bodies += body
                rendered += replacedText
                paragraphLinks.add(clippedLinks(chapter.formatting.getOrNull(index)?.links.orEmpty(), part, partial))
                if (indentFirstLine) {
                    markParagraphIndent(builder, builder.length)
                }
                val textStart = builder.length
                builder.append(replacedText)
                if (indentFirstLine) {
                    markSoftBreaks(builder, textStart, replacedText, null, source.indentPolicy.softBreakContinuation)
                }
                originalRanges += textStart..(builder.length - 1)
                contentSpans += ReaderContentSpan(contentKey, textStart, builder.length, true, body.length)
                val fontScale = ReaderType.scaleOf(kind)
                val baseRole = if (kind.headingLike) ColorRole.Explicit else ColorRole.Body
                val color = if (kind.headingLike) normalColor else 0
                val weight = if (kind.headingLike) Weight.Bold else Weight.SemiBold
                val replacedDecision = targetDecision
                val replacedFont = fontFor(replacedDecision, kind)
                val run = StyleRun(
                    start, builder.length, fontScale, weight, color,
                    role = baseRole, font = replacedFont,
                )
                styles += run
                builder.setSpan(runSpan(run), start, builder.length, SPAN_FLAGS)
                val end = builder.length
                ranges += start..end
                builder.append("\n\n")
                addBlock(
                    start, builder.length, replacedDecision,
                    kind, alignment, index,
                    preformatted = preformatted,
                    softBreaks = softBreakOffsets(replacedText, textStart, null),
                    indentFirstLine = indentFirstLine,
                    continues = continues,
                    resumed = resumed,
                )
                return@forEachIndexed
            }
            if (indentFirstLine) markParagraphIndent(builder, builder.length)
            val originalStart = builder.length
            bodies += body
            rendered += body
            builder.append(body)
            originalRanges += originalStart..(builder.length - 1)
            contentSpans += ReaderContentSpan(contentKey, originalStart, builder.length)
            val rawLinks = clippedLinks(chapter.formatting.getOrNull(index)?.links.orEmpty(), part, partial)
            paragraphLinks.add(rawLinks)
            rawLinks.forEach { link ->
                val a = link.start.coerceIn(0, body.length)
                val b = link.end.coerceIn(a, body.length)
                if (b > a && body.substring(a, b).isNotBlank() && !body.substring(a, b).all { it == IMAGE_PLACEHOLDER }) {
                    links += ResolvedLink(originalStart + a, originalStart + b, link.target, link.kind)
                    markLink(originalStart + a, originalStart + b)
                }
            }
            builder.markStrayPlaceholders(body, originalStart, textSizePx)
            val fontScale = ReaderType.scaleOf(kind)
            // 只改正文：小标题类段落仍走 normalColor（显式色），避免行内标题跟着变色。
            val baseRole = if (kind.headingLike) ColorRole.Explicit else ColorRole.Body
            val baseColor = if (kind.headingLike) normalColor else 0
            val baseFallback = if (kind.headingLike) normalColor else bodyColor
            val sourceBlockDecision = workDecision
            val sourceFont = fontFor(sourceBlockDecision, kind)
            val inline = clippedRuns(preserved?.runs.orEmpty(), part, partial)
                .filter { it.start >= 0 && it.end <= body.length && it.end > it.start }
            val slicedSoftBreaks: List<Int>? = if (partial) {
                format?.softBreaks.orEmpty().mapNotNull { pos ->
                    if (pos in safeStart until safeEnd && body.getOrNull(pos - safeStart) == '\n') pos - safeStart else null
                }
            } else {
                null
            }
            var cursor = 0
            fun style(
                a: Int,
                b: Int,
                scale: Float,
                weight: Weight,
                color: Int,
                italic: Boolean = false,
                role: ColorRole = ColorRole.Body,
            ) {
                if (a >= b) return
                val run = StyleRun(
                    originalStart + a, originalStart + b, scale, weight, color, italic, role,
                    font = sourceFont,
                )
                styles += run
                builder.setSpan(runSpan(run), run.start, run.end, SPAN_FLAGS)
            }
            for (r in inline) {
                // Malformed/overlapping ranges are ignored; generated runs are sorted and disjoint.
                if (r.start < cursor) continue
                style(cursor, r.start, fontScale, if (kind.headingLike) Weight.Bold else Weight.SemiBold, baseColor, role = baseRole)
                val authorColor = r.color
                val resolved = readableSourceColor(authorColor, baseFallback)
                val explicit = authorColor != null && resolved == authorColor
                style(
                    r.start, r.end, (fontScale * r.scale).coerceIn(.5f, 3f),
                    if (r.bold || kind.headingLike) Weight.Bold else Weight.SemiBold,
                    if (explicit) resolved else baseColor, r.italic,
                    role = if (explicit) ColorRole.Explicit else baseRole,
                )
                cursor = r.end
            }
            style(cursor, body.length, fontScale,
                if (kind.headingLike) Weight.Bold else Weight.SemiBold,
                baseColor, role = baseRole)
            if (indentFirstLine) {
                markSoftBreaks(builder, originalStart, body, slicedSoftBreaks, source.indentPolicy.softBreakContinuation)
            }
            val sourceSoftBreaks = softBreakOffsets(body, originalStart, slicedSoftBreaks)
            var translationBlockStart = -1
            var translationTextStart = -1
            var translatedBlockDecision: LanguageDecision? = null
            if (source.translationEnabled && !translation.isNullOrBlank()) {
                builder.append("\n\n")
                addBlock(
                    start, builder.length, sourceBlockDecision, kind, alignment, index,
                    preformatted, sourceSoftBreaks,
                    indentFirstLine = indentFirstLine,
                    continues = continues,
                    resumed = resumed,
                )
                translationBlockStart = builder.length
                val translationStart = builder.length
                if (indentFirstLine) {
                    markParagraphIndent(builder, builder.length)
                }
                translationTextStart = builder.length
                builder.append(translation.trim())
                contentSpans += ReaderContentSpan(contentKey, translationTextStart, builder.length, true)
                if (indentFirstLine) {
                    markSoftBreaks(builder, translationTextStart, translation.trim(), null, source.indentPolicy.softBreakContinuation)
                }
                builder.setSpan(RoleColorSpan(palette, ColorRole.Translation), translationStart, builder.length, SPAN_FLAGS)
                val translatedDecision = targetDecision
                translatedBlockDecision = translatedDecision
                val translatedFont = fontFor(translatedDecision, kind)
                if (kind.headingLike) {
                    val translationRun = StyleRun(
                        translationStart, builder.length, ReaderType.scaleOf(kind), Weight.Bold, 0,
                        role = ColorRole.Translation, font = translatedFont,
                    )
                    styles += translationRun
                    builder.setSpan(runSpan(translationRun), translationStart, builder.length, SPAN_FLAGS)
                } else {
                    builder.setSpan(SemiBoldSpan(), translationStart, builder.length, SPAN_FLAGS)
                    applyBodyFont(translationStart, builder.length, translatedFont)
                    styles += StyleRun(
                        translationStart, builder.length, 1f, Weight.SemiBold, 0,
                        role = ColorRole.Translation, font = translatedFont,
                    )
                }
            }
            val end = builder.length
            ranges += start..end
            builder.append("\n\n")
            if (translationBlockStart >= 0) {
                addBlock(
                    translationBlockStart, builder.length, translatedBlockDecision!!,
                    kind, alignment, index, preformatted,
                    softBreakOffsets(translation.orEmpty().trim(), translationTextStart, null),
                    indentFirstLine = indentFirstLine,
                    continues = continues,
                    resumed = resumed,
                )
            } else {
                addBlock(
                    start, builder.length, sourceBlockDecision, kind, alignment, index,
                    preformatted, sourceSoftBreaks,
                    indentFirstLine = indentFirstLine,
                    continues = continues,
                    resumed = resumed,
                )
            }
        }

        if (includeEndNotes && chapter.endNotes.isNotBlank()) {
            val label = if (source.isChinese) "章末注释" else "Chapter End Notes"
            val labelStart = builder.length
            appendHeading(label, BlockKind.SectionLabel)
            block(labelStart, label, BlockKind.SectionLabel, decision = generatedDecision(label))
            appendSectionParagraphs(
                chapter.endNotesParagraphs,
                chapter.endNotesParagraphs.indices.map {
                    source.translations["${chapter.index}:endnote:$it"]?.text
                },
                keyPrefix = "endnote",
                noteLinks = chapter.endNoteLinks,
                sectionFormats = chapter.endNoteFormatting,
                paragraphIdBase = -30_000,
            )
        }
        if (includeAfterword && chapter.afterword.isNotBlank()) {
            val label = if (source.isChinese) "后记" else "Afterword"
            val labelStart = builder.length
            appendHeading(label, BlockKind.NoteHeading)
            block(labelStart, label, BlockKind.NoteHeading, decision = generatedDecision(label))
            appendSectionParagraphs(
                chapter.afterwordParagraphs,
                chapter.afterwordParagraphs.indices.map {
                    source.translations["${chapter.index}:afterword:$it"]?.text
                },
                keyPrefix = "afterword",
                noteLinks = chapter.afterwordLinks,
                sectionFormats = chapter.afterwordFormatting,
                paragraphIdBase = -40_000,
            )
        }
        return BuiltText(
            text = builder,
            ranges = ranges,
            originalRanges = originalRanges,
            paragraphs = rendered,
            originalParagraphs = bodies,
            styles = styles,
            objects = objects,
            imageSlots = imageSlots,
            palette = palette,
            indentPolicy = source.indentPolicy,
            blocks = blocks,
            imageClamped = imageClamped,
            pendingImages = pendingImages,
            contentSpans = contentSpans,
            displayIsTranslation = source.translationEnabled &&
                source.translationDisplay == TranslationDisplayMode.REPLACE,
            links = links.sortedBy { it.from },
            paragraphLinks = paragraphLinks,
            fonts = fonts,
        )
    }

    fun linkAt(links: List<ResolvedLink>, offset: Int): ResolvedLink? {
        if (links.isEmpty()) return null
        var lo = 0
        var hi = links.size - 1
        var candidate = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (links[mid].from <= offset) { candidate = mid; lo = mid + 1 } else hi = mid - 1
        }
        var i = candidate
        var steps = 0
        while (i >= 0 && steps < 3) {
            val link = links[i]
            if (offset < link.to) return link
            i--; steps++
        }
        return null
    }

    /** 行内图片的落地尺寸：先按原始比例铺满版心，再受"九成视口高"约束。 */
    fun imageBlockSize(image: ChapterImage, contentWidth: Int, contentHeight: Int): ImageBox {
        val maxWidth = contentWidth.coerceAtLeast(1)
        val ratio = if (image.width > 0 && image.height > 0) {
            image.height.toFloat() / image.width.toFloat()
        } else {
            DEFAULT_IMAGE_RATIO
        }
        var width = maxWidth
        var height = (maxWidth * ratio).toInt().coerceAtLeast(1)
        val maxHeight = (contentHeight * IMAGE_MAX_VIEWPORT_RATIO).toInt().coerceAtLeast(1)
        val clamped = height > maxHeight
        if (clamped) {
            height = maxHeight
            width = (maxHeight / ratio).toInt().coerceIn(1, maxWidth)
        }
        return ImageBox(width, height, clamped)
    }

    fun lastContentBottom(
        layout: ReaderTextLayout,
        paint: TextPaint,
        inkDescent: Int = inkDescentOf(paint),
    ): Int {
        val lineCount = layout.lineCount
        if (lineCount == 0) return 0
        val text = layout.text
        var last = lineCount - 1
        while (last > 0) {
            val from = layout.getLineStart(last)
            val to = layout.getLineEnd(last)
            var hasContent = false
            var index = from
            while (index < to) {
                if (!text[index].isWhitespace()) {
                    hasContent = true
                    break
                }
                index++
            }
            if (hasContent) break
            last--
        }
        return maxOf(layout.getLineBottom(last), layout.getLineBaseline(last) + inkDescent)
    }

    /** 墨迹下沿：字体 descent 再补半圈描边，避免合成半粗被裁掉一两个像素。 */
    fun inkDescentOf(paint: TextPaint): Int =
        ceil(paint.fontMetrics.descent.toDouble()).toInt() + 1 +
            ceil((paint.textSize * INK_BUDGET_RATIO / 2f).toDouble()).toInt()

    fun inkDescentOf(built: BuiltText, paint: TextPaint): Int {
        var max = inkDescentOf(paint)
        val fontPx = paint.textSize
        for (font in built.blocks.asSequence().map { it.bodyFont }.distinct()) {
            if (font == ReaderBodyFont.SYSTEM) continue
            val probe = TextPaint().apply {
                textSize = fontPx
                typeface = built.fonts.face(font).regularTypeface
            }
            val value = inkDescentOf(probe)
            if (value > max) max = value
        }
        return max
    }

    /** 命中某偏移所属的字号/颜色/字重档。styles 按 start 升序，二分即可。 */
    fun styleAt(styles: List<StyleRun>, offset: Int): StyleRun? {
        var lo = 0
        var hi = styles.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val run = styles[mid]
            when {
                offset < run.start -> hi = mid - 1
                offset >= run.end -> lo = mid + 1
                else -> return run
            }
        }
        return null
    }

    fun resolveDisplaySelectionRange(
        originalRanges: List<IntRange>,
        paragraphs: List<String>,
        paragraphIndex: Int,
        startOffset: Int,
        endOffset: Int,
    ): SpanRange? {
        val from = displayAbsoluteOffset(originalRanges, paragraphs, paragraphIndex, startOffset)
            ?: return null
        val to = displayAbsoluteOffset(originalRanges, paragraphs, paragraphIndex, endOffset)
            ?: return null
        return if (to > from) SpanRange(from, to) else null
    }


    fun resolveSelectionRange(
        originalRanges: List<IntRange>,
        paragraphs: List<String>,
        translationIndex: TranslatedSpanIndex,
        segment: SelectionSegment,
    ): SpanRange? {
        if (segment.layer == HighlightAnchorLayer.TRANSLATION) {
            val span = translationIndex.find(segment.translationKey, segment.paragraphIndex)
            if (span != null) {
                val length = translationIndex.lengthOf(span)
                if (length <= 0) return null
                val from = span.start + segment.startOffset.coerceIn(0, length)
                val to = span.start + segment.endOffset.coerceIn(0, length)
                return if (to > from) SpanRange(from, to) else null
            }
        }
        return resolveDisplaySelectionRange(
            originalRanges,
            paragraphs,
            segment.paragraphIndex,
            segment.startOffset,
            segment.endOffset,
        )
    }

    fun selectionDisplayOffset(
        originalRanges: List<IntRange>,
        paragraphs: List<String>,
        translationIndex: TranslatedSpanIndex,
        segment: SelectionSegment,
        end: Boolean,
    ): Int? {
        if (segment.layer == HighlightAnchorLayer.TRANSLATION) {
            val span = translationIndex.find(segment.translationKey, segment.paragraphIndex)
            if (span != null) {
                val length = translationIndex.lengthOf(span)
                if (length <= 0) return null
                val offset = if (end) segment.endOffset else segment.startOffset
                return span.start + offset.coerceIn(0, length)
            }
        }
        return displayAbsoluteOffset(
            originalRanges,
            paragraphs,
            segment.paragraphIndex,
            if (end) segment.endOffset else segment.startOffset,
        )
    }

    fun jumpDisplayOffset(
        ranges: List<IntRange>,
        originalParagraphs: List<String>,
        contentSpans: List<ReaderContentSpan>,
        layoutText: CharSequence,
        destination: ReaderDestination.SourcePosition,
        currentProfile: String,
    ): Int? {
        val anchor = destination.anchor
        val piece = anchor.translatedPiece
        if (anchor.layer != HighlightAnchorLayer.TRANSLATION && piece == null) return null
        val localStart = ranges.getOrNull(destination.paragraph)?.first
        val primary = contentSpans.firstOrNull { it.start == localStart }
        if (anchor.layer == HighlightAnchorLayer.ORIGINAL && primary?.translated != true) return null
        val key = primary?.key
        val span = contentSpans.firstOrNull {
            it.translated && if (key != null) it.key == key else contentKeyParagraph(it.key) == destination.paragraph
        } ?: return null
        val length = span.end - span.start
        if (length <= 0) return null
        if (piece != null && span.key.substringAfter('@', "") == piece.chunk.removePrefix("@")) {
            val expected = if (piece.profile == currentProfile) piece.startOffset else -1
            val at = locateExcerpt(layoutText.subSequence(span.start, span.end).toString(),
                piece.quote, expected, piece.beforeText, piece.afterText)
            if (at != null) return span.start + at
        }
        val saved = anchor.translationOffset
        val local = if (piece == null && saved != null &&
            anchor.translationProfile.isNotEmpty() &&
            anchor.translationProfile == currentProfile
        ) {
            saved.coerceIn(0, length)
        } else {
            val sourceLength = originalParagraphs.getOrNull(destination.paragraph)?.trim()?.length ?: 0
            when {
                sourceLength <= 0 -> saved?.coerceIn(0, length) ?: 0
                else -> scaleOffset(destination.offset, sourceLength, length)
            }
        }
        return span.start + local.coerceIn(0, length - 1)
    }

    fun displayAbsoluteOffset(
        originalRanges: List<IntRange>,
        paragraphs: List<String>,
        paragraphIndex: Int,
        offset: Int,
    ): Int? {
        val range = originalRanges.getOrNull(paragraphIndex) ?: return null
        val total = range.last - range.first + 1
        if (total <= 0) return null
        val text = paragraphs.getOrNull(paragraphIndex).orEmpty()
        if (text.isEmpty()) return null
        val limit = minOf(total, text.length)
        if (limit <= 0) return null
        return range.first + offset.coerceIn(0, limit)
    }

    /** 将已保存的原文段号和段内偏移映射到当前排版串。显示选区使用 [resolveDisplaySelectionRange]。 */
    fun resolveStoredSourceRange(
        originalRanges: List<IntRange>,
        paragraphs: List<String>,
        paragraphIndex: Int,
        startOffset: Int,
        endOffset: Int,
        quote: String?,
        originalParagraphs: List<String>? = null,
        displayIsTranslation: Boolean = false,
    ): SpanRange? {
        val original = originalRanges.getOrNull(paragraphIndex) ?: return null
        val total = original.last - original.first + 1
        if (total <= 0) return null
        val source = originalParagraphs?.getOrNull(paragraphIndex).orEmpty()
        val paragraph = paragraphs.getOrNull(paragraphIndex).orEmpty()
        val displayedIsSource = source.isNotEmpty() && paragraph == source
        if (displayIsTranslation && !displayedIsSource) {
            val sourceLength = if (source.isEmpty()) total else source.length
            val from = scaleOffset(startOffset, sourceLength, total)
            val to = scaleOffset(endOffset, sourceLength, total)
            return if (to > from) SpanRange(original.first + from, original.first + to) else null
        }
        if (paragraph.isEmpty()) return null
        // 屏幕上是原文：偏移直接可用，但要用引文校验一次。
        if (startOffset in 0 until total && endOffset in (startOffset + 1)..total) {
            if (quote.isNullOrEmpty() || matchesAt(paragraph, startOffset, quote)) {
                return SpanRange(original.first + startOffset, original.first + endOffset)
            }
        }
        if (!quote.isNullOrEmpty()) {
            val at = paragraph.indexOf(quote)
            if (at >= 0) return SpanRange(original.first + at, original.first + at + quote.length)
        }
        return null
    }

    /** 只有引文仍可定位时才绘制。切源后的比例坐标仅供导航使用。 */
    fun resolveStoredTranslationRange(
        contentSpans: List<ReaderContentSpan>,
        text: CharSequence,
        paragraphIndex: Int,
        sourceStartOffset: Int,
        sourceEndOffset: Int,
        sourceQuote: String?,
        originalParagraphs: List<String>,
        translationProfile: String,
        currentProfile: String,
        translationKey: String,
        translationQuote: String?,
        translationStartOffset: Int?,
        translationEndOffset: Int?,
        displayIsTranslation: Boolean,
    ): SpanRange? {
        val span = contentSpans.firstOrNull { it.translated && it.key == translationKey }
            ?: contentSpans.firstOrNull {
                it.translated && contentKeyParagraph(it.key) == paragraphIndex
            }
            ?: return null
        return resolveStoredTranslationRangeIn(
            span, text, paragraphIndex, sourceStartOffset, sourceEndOffset, sourceQuote,
            originalParagraphs, translationProfile, currentProfile, translationQuote,
            translationStartOffset, translationEndOffset,
        )
    }

    /** 与 [resolveStoredTranslationRange] 同口径，但译文块从预索引直接取（O(1)）。 */
    fun resolveStoredTranslationRange(
        translationIndex: TranslatedSpanIndex,
        text: CharSequence,
        paragraphIndex: Int,
        sourceStartOffset: Int,
        sourceEndOffset: Int,
        sourceQuote: String?,
        originalParagraphs: List<String>,
        translationProfile: String,
        currentProfile: String,
        translationKey: String,
        translationQuote: String?,
        translationStartOffset: Int?,
        translationEndOffset: Int?,
        displayIsTranslation: Boolean,
    ): SpanRange? {
        val span = translationIndex.find(translationKey, paragraphIndex) ?: return null
        return resolveStoredTranslationRangeIn(
            span, text, paragraphIndex, sourceStartOffset, sourceEndOffset, sourceQuote,
            originalParagraphs, translationProfile, currentProfile, translationQuote,
            translationStartOffset, translationEndOffset,
        )
    }

    private fun resolveStoredTranslationRangeIn(
        span: ReaderContentSpan,
        text: CharSequence,
        paragraphIndex: Int,
        sourceStartOffset: Int,
        sourceEndOffset: Int,
        sourceQuote: String?,
        originalParagraphs: List<String>,
        translationProfile: String,
        currentProfile: String,
        translationQuote: String?,
        translationStartOffset: Int?,
        translationEndOffset: Int?,
    ): SpanRange? {
        if (span.start < 0 || span.end > text.length || span.end <= span.start) return null
        val quote = translationQuote ?: return null
        val body = text.subSequence(span.start, span.end).toString()
        val offset = translationStartOffset?.takeIf { translationProfile == currentProfile } ?: -1
        val start = locateExcerpt(body, quote, offset) ?: return null
        return SpanRange(span.start + start, span.start + start + quote.length)
    }

    /** 原文偏移 → 当前排版偏移。 */
    fun displayOffset(
        originalRanges: List<IntRange>,
        originalParagraphs: List<String>,
        paragraphIndex: Int,
        offset: Int,
    ): Int {
        val range = originalRanges.getOrNull(paragraphIndex) ?: return offset
        val total = range.last - range.first + 1
        val source = originalParagraphs.getOrNull(paragraphIndex)?.length ?: return offset
        if (total <= 0 || source <= 0 || total == source) return offset
        return scaleOffset(offset, source, total)
    }

    /** 屏幕偏移 → 原文偏移：进度落库前把「仅译文」下的坐标换回原文坐标。 */
    fun originalOffset(
        originalRanges: List<IntRange>,
        originalParagraphs: List<String>,
        paragraphIndex: Int,
        offset: Int,
    ): Int {
        val range = originalRanges.getOrNull(paragraphIndex) ?: return offset
        val total = range.last - range.first + 1
        val source = originalParagraphs.getOrNull(paragraphIndex)?.length ?: return offset
        if (total <= 0 || source <= 0 || total == source) return offset
        return scaleOffset(offset, total, source)
    }

    private fun scaleOffset(offset: Int, fromLength: Int, toLength: Int): Int =
        if (fromLength <= 0 || toLength <= 0) {
            0
        } else {
            (offset.toFloat() * toLength / fromLength).roundToInt().coerceIn(0, toLength)
        }


    fun matchesAt(paragraph: String, start: Int, quote: String): Boolean =
        start >= 0 && start + quote.length <= paragraph.length &&
            paragraph.regionMatches(start, quote, 0, quote.length)

    private const val SPAN_FLAGS = SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE

    private fun SpannableStringBuilder.markStrayPlaceholders(
        body: String,
        offset: Int,
        textSizePx: Int,
    ) {
        var at = body.indexOf(IMAGE_PLACEHOLDER)
        if (at < 0) return
        val height = (textSizePx * IMAGE_STUB_HEIGHT_RATIO).toInt().coerceAtLeast(1)
        val width = (textSizePx * IMAGE_STUB_WIDTH_RATIO).toInt().coerceAtLeast(1)
        while (at >= 0) {
            setSpan(
                InlineImageStubSpan(width, height),
                offset + at,
                offset + at + 1,
                SPAN_FLAGS,
            )
            at = body.indexOf(IMAGE_PLACEHOLDER, at + 1)
        }
    }
}
