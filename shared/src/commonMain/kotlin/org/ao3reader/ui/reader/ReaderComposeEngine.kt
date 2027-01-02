package org.ao3reader.ui.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import kotlin.time.TimeSource
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.model.LanguageDecision
import org.ao3reader.core.model.LanguageRoute
import org.ao3reader.core.model.LayoutLanguageRouter
import org.ao3reader.core.model.LinkFormat
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.PageBreaker
import org.ao3reader.core.model.ParagraphFormat
import org.ao3reader.core.model.ReaderBlockAlign
import org.ao3reader.core.model.ReaderBodyFont
import org.ao3reader.core.model.ReaderInk
import org.ao3reader.core.model.ReaderSettings
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.TranslationLanguage
import org.ao3reader.core.model.TranslationTextColor
import org.ao3reader.core.model.isImageParagraph
import org.ao3reader.core.parsing.SentenceSplitter
import org.ao3reader.ui.common.color
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt

internal enum class LayoutEngineMode {
    SKIA,
    ENGLISH_KP,
    MIXED_CJK,
    MULTILINGUAL,
}

/**
 * Atomic content units produced from a [Chapter] (or [ChapterSlice]) + its active translation map.
 * Each unit carries the exact [translationKey] expected by [ReaderTranslationController].
 */
internal sealed interface ReaderItem {
    val key: String
    /** Body paragraph index, or -1 for front/back matter. */
    val paragraphIndex: Int
    /** Starting character offset inside [paragraphIndex] when a long paragraph is sliced. */
    val paragraphOffset: Int get() = 0
    /** Exact key matching `chapterTranslationItems(chapter)` (null for non-translatable items). */
    val translationKey: String?
    val gapAfterPxFactor: Float

    data class TextBlock(
        override val key: String,
        override val paragraphIndex: Int,
        override val paragraphOffset: Int = 0,
        override val translationKey: String?,
        val text: String,
        val annotated: AnnotatedString,
        val style: TextStyle,
        val format: ParagraphFormat? = null,
        val links: List<LinkFormat>,
        val layer: HighlightAnchorLayer,
        val selectable: Boolean,
        val isSectionHeading: Boolean = false,
        val isNoteSurface: Boolean = false,
        val isAudioBlock: Boolean = false,
        val layoutMode: LayoutEngineMode = LayoutEngineMode.SKIA,
        val hyphenLanguage: String? = null,
        val multilingualLang: String? = null,
        val languageTag: String? = null,
        val firstLineIndentFactor: Float = 0f,
        val softBreakIndentFactor: Float = 0f,
        val continues: Boolean = false,
        val resumed: Boolean = false,
        val chineseFamily: FontFamily? = null,
        val latinFamily: FontFamily? = null,
        val surfaceColor: Color = Color.White,
        /** Original paragraph length when displayed in REPLACE mode, for proportional anchor/progress scaling. */
        val sourceLength: Int? = null,
        /** Android `settings.lineHeight` multiplier applied to natural font height (`descent - ascent`). */
        val lineHeightMultiplier: Float = 1.55f,
        val isHeading: Boolean = false,
        val bodyFont: ReaderBodyFont = ReaderBodyFont.SYSTEM,
        val blockKind: BlockKind = BlockKind.Body,
        val alignment: ReaderBlockAlign = ReaderBlockAlign.DEFAULT,
        override val gapAfterPxFactor: Float = 1.0f,
    ) : ReaderItem {
        /** Converts a paragraph-global character offset into this block's local offset (1:1 exact). */
        fun toDisplayOffset(globalOffset: Int): Int =
            (globalOffset - paragraphOffset).coerceIn(0, text.length)

        /** Converts a local character offset in this block into a paragraph-global character offset. */
        fun toGlobalOffset(displayOffset: Int): Int =
            paragraphOffset + displayOffset.coerceIn(0, text.length)
    }

    data class HorizontalRule(
        override val key: String,
        override val paragraphIndex: Int,
        override val gapAfterPxFactor: Float = 0.4f,
    ) : ReaderItem {
        override val translationKey: String? = null
    }

    data class ImageBlock(
        override val key: String,
        override val paragraphIndex: Int,
        val image: ChapterImage?,
        override val gapAfterPxFactor: Float = 0.5f,
    ) : ReaderItem {
        override val translationKey: String? = null
    }
}

private fun ReaderBlockAlign.toComposeAlign(): TextAlign = when (this) {
    ReaderBlockAlign.CENTER -> TextAlign.Center
    ReaderBlockAlign.RIGHT -> TextAlign.End
    ReaderBlockAlign.LEFT -> TextAlign.Start
    ReaderBlockAlign.JUSTIFY, ReaderBlockAlign.DEFAULT -> TextAlign.Justify
}

private fun Char.isCjkScript(): Boolean {
    val c = code
    return c in 0x3400..0x9FFF ||
        c in 0xF900..0xFAFF ||
        c in 0x3000..0x303F ||
        c in 0xFF00..0xFFEF ||
        c in 0x3040..0x30FF ||
        c in 0xAC00..0xD7AF
}

internal fun buildBaseAnnotated(
    text: String,
    format: ParagraphFormat?,
    links: List<LinkFormat>,
    linkColor: Color,
    chineseFamily: FontFamily? = null,
    latinFamily: FontFamily? = null,
    baseFontSizeSp: Float = 18f,
    baseColor: Color = Color.Black,
    surfaceColor: Color = Color.White,
): AnnotatedString = buildAnnotatedString {
    append(text)
    val len = text.length
    if (len == 0) return@buildAnnotatedString

    // Android LangBlock uses a single resolved fontFamily per block (no per-character CJK/Latin splitting).
    format?.runs?.forEach { run ->
        val s = run.start.coerceIn(0, len)
        val e = run.end.coerceIn(s, len)
        if (e > s) {
            val sc = run.scale.coerceIn(0.5f, 3f)
            val resolvedColor = run.color?.let { readableSourceColor(it, baseColor, surfaceColor) }
                ?.takeIf { it != baseColor }
            if (run.bold || run.italic || sc != 1f || resolvedColor != null) {
                addStyle(
                    SpanStyle(
                        fontWeight = if (run.bold) FontWeight.Bold else null,
                        fontStyle = if (run.italic) FontStyle.Italic else null,
                        fontSize = if (sc != 1f) (baseFontSizeSp * sc).sp else androidx.compose.ui.unit.TextUnit.Unspecified,
                        color = resolvedColor ?: Color.Unspecified,
                    ),
                    s,
                    e,
                )
            }
        }
    }

    links.forEachIndexed { index, link ->
        val s = link.start.coerceIn(0, len)
        val e = link.end.coerceIn(s, len)
        if (e > s) {
            addStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline), s, e)
            addStringAnnotation("link", index.toString(), s, e)
        }
    }
}

private fun fontFamilyForDecision(
    decision: LanguageDecision,
    isBody: Boolean,
    bodyFonts: ReaderFontSet,
): FontFamily {
    if (!isBody) return FontFamily.Default
    val tag = decision.normalizedTag?.let(LayoutLanguageRouter::normalizeTag)
    val lang = tag?.substringBefore('-')?.lowercase()
    return when {
        lang == "zh" -> bodyFonts.fontFamilyFor(true)
        lang == "en" -> bodyFonts.fontFamilyFor(false)
        tag != null -> bodyFonts.fontFamily(ReaderBodyFont.SYSTEM)
        decision.route == LanguageRoute.ZH_HANS -> bodyFonts.fontFamilyFor(true)
        decision.route == LanguageRoute.EN -> bodyFonts.fontFamilyFor(false)
        else -> bodyFonts.fontFamily(ReaderBodyFont.SYSTEM)
    }
}

private data class ResolvedEngine(
    val mode: LayoutEngineMode,
    val hyphenLang: String? = null,
    val multilingualLang: String? = null,
    val languageTag: String? = null,
)

/**
 * Exact 1:1 port of Android's `ReaderTextLayout.planFor` + `ReaderLayoutPolicy`:
 *  - Headings / preformatted -> `SKIA` (`StaticLayout`).
 *  - Chinese (`zh-*`) -> `MIXED_CJK` (except `CENTER`/`RIGHT` -> `SKIA`).
 *  - 15 `MULTILINGUAL_BODY_LANGUAGES` (`fr, de, ru, es, pt, it, el, ja, ko, uk, pl, nl, tr, id, vi`)
 *    with `DEFAULT`/`JUSTIFY`/`LEFT` -> `MULTILINGUAL` (`MixedLineBreaker` + `MultilingualBreaks`).
 *  - English (`en`) with `DEFAULT`/`JUSTIFY`/`LEFT` -> `ENGLISH_KP` (or `MIXED_CJK` if paragraph contains Han).
 *  - Other/RTL/unsupported -> `SKIA`.
 */
private fun resolveLayoutMode(
    decision: LanguageDecision,
    text: String,
    align: ReaderBlockAlign,
    preformatted: Boolean,
    isHeading: Boolean,
): ResolvedEngine {
    if (isHeading || preformatted) return ResolvedEngine(LayoutEngineMode.SKIA)
    val tag = decision.normalizedTag
    val primaryLang = tag?.substringBefore('-')?.lowercase()
    val allowsJustify = align.allowsEnglishJustification()
    val isChinese = decision.route == LanguageRoute.ZH_HANS || primaryLang == "zh"
    val isMultilingual = decision.route == LanguageRoute.OTHER &&
        primaryLang != null &&
        primaryLang in MULTILINGUAL_BODY_LANGUAGES

    return when {
        isChinese -> if (align == ReaderBlockAlign.CENTER || align == ReaderBlockAlign.RIGHT) {
            ResolvedEngine(LayoutEngineMode.SKIA)
        } else {
            ResolvedEngine(LayoutEngineMode.MIXED_CJK, languageTag = tag ?: "zh-Hans")
        }
        isMultilingual && allowsJustify -> ResolvedEngine(
            mode = LayoutEngineMode.MULTILINGUAL,
            hyphenLang = ReaderHyphenator.resolveLanguage(primaryLang, isChinese = false),
            multilingualLang = primaryLang,
            languageTag = tag ?: primaryLang,
        )
        decision.route == LanguageRoute.EN -> when {
            allowsJustify && containsHan(text) ->
                ResolvedEngine(LayoutEngineMode.MIXED_CJK, languageTag = "zh-Hans")
            align.isEnglishBodySupported() -> ResolvedEngine(
                mode = LayoutEngineMode.ENGLISH_KP,
                hyphenLang = ReaderHyphenator.resolveLanguage(tag ?: "en", isChinese = false),
                languageTag = tag ?: "en",
            )
            else -> ResolvedEngine(LayoutEngineMode.SKIA, languageTag = tag)
        }
        else -> ResolvedEngine(LayoutEngineMode.SKIA, languageTag = tag)
    }
}

/**
 * Builds the flat ordered list of [ReaderItem]s for a chapter (or a single [ChapterSlice] for very
 * long chapters). Matches Android's `ReaderTextComposer` for typography, spacing, language routing,
 * notes styling, and translation rendering.
 */
internal fun buildChapterItems(
    chapter: Chapter,
    settings: ReaderSettings,
    bodyFonts: ReaderFontSet,
    isChinese: Boolean,
    translations: Map<String, ParagraphTranslation>,
    translationEnabled: Boolean,
    translationColor: TranslationTextColor,
    translationDisplay: TranslationDisplayMode,
    images: Map<Int, ChapterImage>,
    slice: ChapterSlice? = null,
    documentLanguageTag: String? = null,
    translationLanguageTag: String? = null,
    surfaceColor: Color = Color.White,
): List<ReaderItem> {
    val estimated = (slice?.paragraphCount ?: chapter.paragraphs.size) * 2 + 8
    val out = ArrayList<ReaderItem>(estimated)
    val bodyColor = settings.bodyTextColor.color()
    val transColor = translationColor.color()
    val isDarkSurface = (surfaceColor.red * 0.299f + surfaceColor.green * 0.587f + surfaceColor.blue * 0.114f) < 0.45f
    val headingColor = if (isDarkSurface) bodyColor else Color.Black
    // 注释普通段落弱化色：与 Android ReaderTextComposer 的 Color.DKGRAY 一致；深色背景下回落正文色。
    val noteColor = if (isDarkSurface) bodyColor else Color(0xFF444444)
    val linkColor = Color(LINK_DAY)
    val audioAccentColor = Color(0xFF801F2D)
    val zhFamily = bodyFonts.fontFamilyFor(true)
    val latinFamily = bodyFonts.fontFamilyFor(false)
    val workDecision = LayoutLanguageRouter.decideForWork(documentLanguageTag)
    val targetDecision = LayoutLanguageRouter.decideTranslation(
        targetTag = TranslationLanguage.normalizeTarget(translationLanguageTag),
    )
    val baseSize = settings.fontSizeSp
    val lineRatio = settings.lineHeight.coerceIn(1.0f, 2.5f)
    // Android appends "\n\n" after every block = 1.0 full natural body line height between blocks.
    val paragraphGapFactor = 1.0f
    val indentSp = if (settings.paragraphIndent) (baseSize * 2f).sp else 0.sp
    val audioByParagraph = if (chapter.audios.isEmpty()) emptyMap() else chapter.audios.associateBy { it.paragraphIndex }

    val includeTitle = slice?.includesTitle ?: true
    val includeSummary = slice?.includesSummary ?: true
    val includeNotes = slice?.includesNotes ?: true
    val includeEndNotes = slice?.includesEndNotes ?: true
    val includeAfterword = slice?.includesAfterword ?: true

    // 1. Chapter title (matches Android ReaderTextComposer: fallback "第 N 章"/"Chapter N",
    //    titleAlignment gated by preserveStyles, SYSTEM bold font, same CHAPTER_TITLE scale for translation).
    if (includeTitle) {
        val titleKey = "${chapter.index}:title"
        val translatedTitle = if (translationEnabled) translations[titleKey]?.text?.trim()?.takeIf { it.isNotBlank() } else null
        val replaceTitle = translationEnabled &&
            translationDisplay == TranslationDisplayMode.REPLACE &&
            translatedTitle != null
        val rawTitle = chapter.title.trim().ifBlank {
            if (isChinese) "第 ${chapter.index + 1} 章" else "Chapter ${chapter.index + 1}"
        }
        val titleAlign = if (settings.preserveStyles && chapter.title.isNotBlank()) {
            chapter.titleAlignment
        } else {
            ReaderBlockAlign.DEFAULT
        }
        val titleFontSp = baseSize * ReaderType.CHAPTER_TITLE
        val titleLineSp = maxOf(titleFontSp * 1.26f, baseSize * lineRatio)
        val primaryTitleText = if (replaceTitle) translatedTitle!! else rawTitle
        out += ReaderItem.TextBlock(
            key = if (replaceTitle) "title-tr-${chapter.index}" else "title-${chapter.index}",
            paragraphIndex = -1,
            translationKey = titleKey,
            text = primaryTitleText,
            annotated = AnnotatedString(primaryTitleText),
            style = TextStyle(
                fontFamily = FontFamily.Default,
                fontSize = titleFontSp.sp,
                lineHeight = titleLineSp.sp,
                fontWeight = FontWeight.Bold,
                color = headingColor,
                textAlign = if (titleAlign == ReaderBlockAlign.DEFAULT) TextAlign.Start else titleAlign.toComposeAlign(),
            ),
            links = emptyList(),
            layer = if (replaceTitle) HighlightAnchorLayer.TRANSLATION else HighlightAnchorLayer.ORIGINAL,
            selectable = false,
            surfaceColor = surfaceColor,
            sourceLength = if (replaceTitle) rawTitle.length else null,
            lineHeightMultiplier = lineRatio,
            isHeading = true,
            bodyFont = ReaderBodyFont.SYSTEM,
            blockKind = BlockKind.ChapterTitle,
            alignment = titleAlign,
            gapAfterPxFactor = paragraphGapFactor,
        )
        if (!replaceTitle && translatedTitle != null) {
            out += ReaderItem.TextBlock(
                key = "title-tr-${chapter.index}",
                paragraphIndex = -1,
                translationKey = titleKey,
                text = translatedTitle,
                annotated = AnnotatedString(translatedTitle),
                style = TextStyle(
                    fontFamily = FontFamily.Default,
                    fontSize = titleFontSp.sp,
                    lineHeight = titleLineSp.sp,
                    fontWeight = FontWeight.Bold,
                    color = transColor,
                    textAlign = if (titleAlign == ReaderBlockAlign.DEFAULT) TextAlign.Start else titleAlign.toComposeAlign(),
                ),
                links = emptyList(),
                layer = HighlightAnchorLayer.TRANSLATION,
                selectable = false,
                surfaceColor = surfaceColor,
                lineHeightMultiplier = lineRatio,
                isHeading = true,
                bodyFont = ReaderBodyFont.SYSTEM,
                blockKind = BlockKind.ChapterTitle,
                alignment = titleAlign,
                gapAfterPxFactor = paragraphGapFactor,
            )
        }
    }

    fun appendNoteGroup(
        heading: String,
        headingKind: BlockKind,
        prefix: String,
        paragraphs: List<String>,
        linkGroups: List<List<LinkFormat>>,
        sectionFormats: List<ParagraphFormat>,
    ) {
        if (paragraphs.isEmpty()) return
        val headingScale = ReaderType.scaleOf(headingKind)
        val headingFontSp = baseSize * headingScale
        val headingLineSp = maxOf(headingFontSp * 1.26f, baseSize * lineRatio)
        out += ReaderItem.TextBlock(
            key = "$prefix-h-${chapter.index}",
            paragraphIndex = -1,
            translationKey = null,
            text = heading,
            annotated = AnnotatedString(heading),
            style = TextStyle(
                fontFamily = FontFamily.Default,
                fontSize = headingFontSp.sp,
                lineHeight = headingLineSp.sp,
                fontWeight = FontWeight.Bold,
                color = headingColor,
            ),
            links = emptyList(),
            layer = HighlightAnchorLayer.ORIGINAL,
            selectable = false,
            isSectionHeading = true,
            isNoteSurface = true,
            surfaceColor = surfaceColor,
            lineHeightMultiplier = lineRatio,
            isHeading = true,
            bodyFont = ReaderBodyFont.SYSTEM,
            blockKind = headingKind,
            alignment = ReaderBlockAlign.DEFAULT,
            gapAfterPxFactor = paragraphGapFactor,
        )
        val hasMatchingFormats = sectionFormats.size == paragraphs.size
        paragraphs.forEachIndexed { idx, para ->
            val trimmedPara = para.trim()
            if (trimmedPara.isEmpty()) return@forEachIndexed
            // 注释里的图片占位段：与正文同款 ImageBlock，映射 key 用 section 负数编码。
            if (trimmedPara.isImageParagraph()) {
                out += ReaderItem.ImageBlock(
                    key = "img-$prefix-${chapter.index}-$idx",
                    paragraphIndex = -1,
                    image = images[sectionImageKey(prefix, idx)],
                    gapAfterPxFactor = paragraphGapFactor,
                )
                return@forEachIndexed
            }
            val rawFormat = if (hasMatchingFormats) sectionFormats.getOrNull(idx) else null
            val format = if (settings.preserveStyles) rawFormat else null
            val rawLinks = rawFormat?.links?.takeIf { it.isNotEmpty() } ?: linkGroups.getOrNull(idx).orEmpty()
            val headingLevel = format?.headingLevel ?: 0
            val kind = when (headingLevel) {
                1 -> BlockKind.Heading1
                2 -> BlockKind.Heading2
                3 -> BlockKind.Heading3
                4 -> BlockKind.Heading4
                5 -> BlockKind.Heading5
                6 -> BlockKind.Heading6
                else -> BlockKind.Body
            }
            val isHeading = kind.headingLike
            val blockScale = if (isHeading) ReaderType.scaleOf(kind) else ReaderType.MUTED
            val preformatted = rawFormat?.preformatted == true
            val align = if (settings.preserveStyles && hasMatchingFormats) {
                rawFormat?.alignment ?: ReaderBlockAlign.DEFAULT
            } else {
                ReaderBlockAlign.DEFAULT
            }
            val shouldIndent = settings.paragraphIndent &&
                !isHeading &&
                !preformatted &&
                align == ReaderBlockAlign.DEFAULT
            val effectiveWeight = if (isHeading) FontWeight.Bold else FontWeight.Normal
            val blockFontSp = baseSize * blockScale
            val blockLineSp = if (isHeading) {
                maxOf(blockFontSp * 1.26f, baseSize * lineRatio)
            } else {
                baseSize * lineRatio
            }
            val effectiveTextAlign = when {
                preformatted -> TextAlign.Start
                isHeading && align == ReaderBlockAlign.DEFAULT -> TextAlign.Start
                else -> align.toComposeAlign()
            }
            val origColor = if (isHeading) headingColor else noteColor

            val tKey = "${chapter.index}:$prefix:$idx"
            val translated = if (translationEnabled) translations[tKey]?.text?.trim()?.takeIf { it.isNotBlank() } else null
            val replace = translationEnabled && translationDisplay == TranslationDisplayMode.REPLACE && translated != null
            val showOriginal = !replace
            val showTranslation = translationEnabled && translated != null

            if (showOriginal) {
                val srcFont = fontFamilyForDecision(workDecision, isBody = !isHeading, bodyFonts = bodyFonts)
                val srcEngine = resolveLayoutMode(
                    decision = workDecision,
                    text = trimmedPara,
                    align = align,
                    preformatted = preformatted,
                    isHeading = isHeading,
                )
                out += ReaderItem.TextBlock(
                    key = "$prefix-$idx-${chapter.index}",
                    paragraphIndex = -1,
                    translationKey = tKey,
                    text = trimmedPara,
                    annotated = buildBaseAnnotated(
                        text = trimmedPara,
                        format = format,
                        links = rawLinks,
                        linkColor = linkColor,
                        chineseFamily = if (isHeading) null else zhFamily,
                        latinFamily = if (isHeading) null else latinFamily,
                        baseFontSizeSp = blockFontSp,
                        baseColor = origColor,
                        surfaceColor = surfaceColor,
                    ),
                    style = TextStyle(
                        fontFamily = srcFont,
                        fontSize = blockFontSp.sp,
                        lineHeight = blockLineSp.sp,
                        fontWeight = effectiveWeight,
                        color = origColor,
                        textAlign = effectiveTextAlign,
                        textIndent = TextIndent(firstLine = if (shouldIndent) indentSp else 0.sp),
                    ),
                    format = format,
                    links = rawLinks,
                    layer = HighlightAnchorLayer.ORIGINAL,
                    selectable = false,
                    isNoteSurface = true,
                    layoutMode = srcEngine.mode,
                    hyphenLanguage = srcEngine.hyphenLang,
                    multilingualLang = srcEngine.multilingualLang,
                    languageTag = srcEngine.languageTag,
                    firstLineIndentFactor = if (shouldIndent) 2f else 0f,
                    softBreakIndentFactor = if (shouldIndent) 2f else 0f,
                    chineseFamily = if (isHeading) null else zhFamily,
                    latinFamily = if (isHeading) null else latinFamily,
                    surfaceColor = surfaceColor,
                    sourceLength = if (translationDisplay == TranslationDisplayMode.REPLACE) trimmedPara.length else null,
                    lineHeightMultiplier = lineRatio,
                    isHeading = isHeading,
                    bodyFont = bodyFonts.resolveBodyFont(workDecision, kind),
                    blockKind = kind,
                    alignment = align,
                    gapAfterPxFactor = paragraphGapFactor,
                )
            }

            if (showTranslation && translated != null) {
                val trFont = fontFamilyForDecision(targetDecision, isBody = !isHeading, bodyFonts = bodyFonts)
                val trEngine = resolveLayoutMode(
                    decision = targetDecision,
                    text = translated,
                    align = align,
                    preformatted = preformatted,
                    isHeading = isHeading,
                )
                val trColor = if (replace) origColor else transColor
                out += ReaderItem.TextBlock(
                    key = "$prefix-tr-$idx-${chapter.index}",
                    paragraphIndex = -1,
                    translationKey = tKey,
                    text = translated,
                    annotated = buildBaseAnnotated(
                        text = translated,
                        format = null,
                        links = emptyList(),
                        linkColor = linkColor,
                        chineseFamily = if (isHeading) null else zhFamily,
                        latinFamily = if (isHeading) null else latinFamily,
                        baseFontSizeSp = blockFontSp,
                        baseColor = trColor,
                        surfaceColor = surfaceColor,
                    ),
                    style = TextStyle(
                        fontFamily = trFont,
                        fontSize = blockFontSp.sp,
                        lineHeight = blockLineSp.sp,
                        fontWeight = effectiveWeight,
                        color = trColor,
                        textAlign = effectiveTextAlign,
                        textIndent = TextIndent(firstLine = if (shouldIndent) indentSp else 0.sp),
                    ),
                    links = emptyList(),
                    layer = HighlightAnchorLayer.TRANSLATION,
                    selectable = false,
                    isNoteSurface = true,
                    layoutMode = trEngine.mode,
                    hyphenLanguage = trEngine.hyphenLang,
                    multilingualLang = trEngine.multilingualLang,
                    languageTag = trEngine.languageTag,
                    firstLineIndentFactor = if (shouldIndent) 2f else 0f,
                    softBreakIndentFactor = if (shouldIndent) 2f else 0f,
                    chineseFamily = if (isHeading) null else zhFamily,
                    latinFamily = if (isHeading) null else latinFamily,
                    surfaceColor = surfaceColor,
                    sourceLength = if (replace) trimmedPara.length else null,
                    lineHeightMultiplier = lineRatio,
                    isHeading = isHeading,
                    bodyFont = bodyFonts.resolveBodyFont(targetDecision, kind),
                    blockKind = kind,
                    alignment = align,
                    gapAfterPxFactor = paragraphGapFactor,
                )
            }
        }
    }

    // 2. Front matter (Summary & Author Notes — localized headings matching Android)
    if (includeSummary && chapter.chapterSummary.isNotBlank()) {
        appendNoteGroup(
            heading = if (isChinese) "章节摘要" else "Chapter Summary",
            headingKind = BlockKind.SectionLabel,
            prefix = "summary",
            paragraphs = chapter.summaryParagraphs,
            linkGroups = chapter.summaryLinks,
            sectionFormats = chapter.summaryFormatting,
        )
    }
    if (includeNotes && chapter.notes.isNotBlank()) {
        appendNoteGroup(
            heading = if (isChinese) "作者注释" else "Chapter Notes",
            headingKind = BlockKind.SectionLabel,
            prefix = "note",
            paragraphs = chapter.notesParagraphs,
            linkGroups = chapter.noteLinks,
            sectionFormats = chapter.noteFormatting,
        )
    }

    // 3. Body paragraphs (sliced if ChapterSlice is supplied, otherwise full chapter)
    val bodyParts: List<SliceParagraph> = slice?.parts ?: chapter.paragraphs.mapIndexed { i, text ->
        SliceParagraph(paragraphIndex = i, start = 0, end = text.length)
    }

    bodyParts.forEach { part ->
        val idx = part.paragraphIndex
        val fullRaw = chapter.paragraphs.getOrNull(idx) ?: return@forEach
        val isPartial = part.start > 0 || part.end < fullRaw.length
        val raw = if (isPartial) {
            fullRaw.substring(part.start.coerceIn(0, fullRaw.length), part.end.coerceIn(0, fullRaw.length))
        } else {
            fullRaw
        }
        val continues = part.end < fullRaw.length &&
            fullRaw.getOrNull(part.end - 1) != '\n' &&
            fullRaw.getOrNull(part.end) != '\n'
        val resumed = part.start > 0 && fullRaw.getOrNull(part.start - 1) != '\n'
        val audio = audioByParagraph[idx]

        when {
            audio != null && !isPartial -> {
                val label = raw.ifBlank { "♫ " + audio.title.ifBlank { "播放音频" } }
                val audioLinks = audio.sources.firstOrNull()?.let { src ->
                    listOf(LinkFormat(0, label.length, src.url, LinkKind.EXTERNAL))
                }.orEmpty()
                out += ReaderItem.TextBlock(
                    key = "audio-${chapter.index}-$idx",
                    paragraphIndex = idx,
                    translationKey = null,
                    text = label,
                    annotated = buildBaseAnnotated(
                        text = label,
                        format = null,
                        links = audioLinks,
                        linkColor = audioAccentColor,
                        chineseFamily = zhFamily,
                        latinFamily = latinFamily,
                        baseFontSizeSp = baseSize * 0.96f,
                        baseColor = audioAccentColor,
                        surfaceColor = surfaceColor,
                    ),
                    style = TextStyle(
                        fontFamily = zhFamily,
                        fontSize = (baseSize * 0.96f).sp,
                        lineHeight = (baseSize * 0.96f * 1.45f).sp,
                        fontWeight = FontWeight.Medium,
                        color = audioAccentColor,
                        textAlign = TextAlign.Start,
                    ),
                    links = audioLinks,
                    layer = HighlightAnchorLayer.ORIGINAL,
                    selectable = false,
                    isAudioBlock = true,
                    surfaceColor = surfaceColor,
                    gapAfterPxFactor = paragraphGapFactor,
                )
            }

            !isPartial && raw.isImageParagraph() -> {
                val img = images[idx]
                out += ReaderItem.ImageBlock(
                    key = "img-${chapter.index}-$idx",
                    paragraphIndex = idx,
                    image = img,
                    gapAfterPxFactor = paragraphGapFactor,
                )
            }

            raw.isNotBlank() -> {
                val fullFormat = chapter.formatting.getOrNull(idx)
                val slicedFormat = if (isPartial && fullFormat != null) {
                    fullFormat.sliceRange(part.start, part.end)
                } else {
                    fullFormat
                }
                val format = if (settings.preserveStyles) slicedFormat else null
                val links = slicedFormat?.links.orEmpty()
                val headingLevel = format?.headingLevel ?: 0
                val kind = when (headingLevel) {
                    1 -> BlockKind.Heading1
                    2 -> BlockKind.Heading2
                    3 -> BlockKind.Heading3
                    4 -> BlockKind.Heading4
                    5 -> BlockKind.Heading5
                    6 -> BlockKind.Heading6
                    else -> BlockKind.Body
                }
                val isHeading = kind.headingLike
                val headingScale = ReaderType.scaleOf(kind)
                val preformatted = fullFormat?.preformatted == true
                val align = if (settings.preserveStyles && chapter.formatting.size == chapter.paragraphs.size) {
                    fullFormat?.alignment ?: ReaderBlockAlign.DEFAULT
                } else {
                    ReaderBlockAlign.DEFAULT
                }
                val shouldIndent = settings.paragraphIndent &&
                    !isHeading &&
                    !preformatted &&
                    align == ReaderBlockAlign.DEFAULT
                val effectiveWeight = if (isHeading) FontWeight.Bold else FontWeight.Normal
                    val blockFontSp = baseSize * headingScale
                val blockLineSp = if (isHeading) {
                    maxOf(blockFontSp * 1.26f, baseSize * lineRatio)
                } else {
                    baseSize * lineRatio
                }
                val effectiveTextAlign = when {
                    preformatted -> TextAlign.Start
                    isHeading && align == ReaderBlockAlign.DEFAULT -> TextAlign.Start
                    else -> align.toComposeAlign()
                }
                val origColor = if (isHeading) headingColor else bodyColor

                val tKey = if (isPartial) "${chapter.index}:$idx@${part.start}-${part.end}" else "${chapter.index}:$idx"
                val trEntry = translations[tKey] ?: if (!isPartial) {
                    resolveParagraphTranslation(chapter.index, idx, fullRaw, translations)
                } else {
                    null
                }
                // Match Android ReaderTextComposer: NEVER inject inline "翻译中…" / "翻译失败" blocks
                // into the body; status & errors belong in ReaderTranslationFooter.
                val trText = trEntry?.text?.trim()?.takeIf { it.isNotBlank() }
                val showOriginal = !translationEnabled ||
                    translationDisplay != TranslationDisplayMode.REPLACE ||
                    trText == null
                val showTranslation = translationEnabled && trText != null

                if (showOriginal) {
                    val srcFont = fontFamilyForDecision(workDecision, isBody = !isHeading, bodyFonts = bodyFonts)
                    val srcEngine = resolveLayoutMode(
                        decision = workDecision,
                        text = raw,
                        align = align,
                        preformatted = preformatted,
                        isHeading = isHeading,
                    )
                    out += ReaderItem.TextBlock(
                        key = "p-${chapter.index}-$idx-${part.start}",
                        paragraphIndex = idx,
                        paragraphOffset = part.start,
                        translationKey = tKey,
                        text = raw,
                        annotated = buildBaseAnnotated(
                            text = raw,
                            format = format,
                            links = links,
                            linkColor = linkColor,
                            chineseFamily = if (isHeading) null else zhFamily,
                            latinFamily = if (isHeading) null else latinFamily,
                            baseFontSizeSp = blockFontSp,
                            baseColor = origColor,
                            surfaceColor = surfaceColor,
                        ),
                        style = TextStyle(
                            fontFamily = srcFont,
                            fontSize = blockFontSp.sp,
                            lineHeight = blockLineSp.sp,
                            fontWeight = effectiveWeight,
                            color = origColor,
                            textAlign = effectiveTextAlign,
                            textIndent = TextIndent(firstLine = if (shouldIndent && !resumed) indentSp else 0.sp),
                        ),
                        format = format,
                        links = links,
                        layer = HighlightAnchorLayer.ORIGINAL,
                        selectable = true,
                            layoutMode = srcEngine.mode,
                        hyphenLanguage = srcEngine.hyphenLang,
                        multilingualLang = srcEngine.multilingualLang,
                        languageTag = srcEngine.languageTag,
                        firstLineIndentFactor = if (shouldIndent) 2f else 0f,
                        softBreakIndentFactor = if (shouldIndent) 2f else 0f,
                        continues = continues,
                        resumed = resumed,
                        chineseFamily = if (isHeading) null else zhFamily,
                        latinFamily = if (isHeading) null else latinFamily,
                        surfaceColor = surfaceColor,
                        sourceLength = if (translationDisplay == TranslationDisplayMode.REPLACE) raw.length else null,
                        lineHeightMultiplier = lineRatio,
                        isHeading = isHeading,
                        bodyFont = bodyFonts.resolveBodyFont(workDecision, kind),
                        blockKind = kind,
                        alignment = align,
                        gapAfterPxFactor = paragraphGapFactor,
                    )
                }

                if (showTranslation && trText != null) {
                    val trFont = fontFamilyForDecision(targetDecision, isBody = !isHeading, bodyFonts = bodyFonts)
                    val trEngine = resolveLayoutMode(
                        decision = targetDecision,
                        text = trText,
                        align = align,
                        preformatted = preformatted,
                        isHeading = isHeading,
                    )
                    val trColor = if (translationDisplay == TranslationDisplayMode.REPLACE) origColor else transColor
                    out += ReaderItem.TextBlock(
                        key = "p-tr-${chapter.index}-$idx-${part.start}",
                        paragraphIndex = idx,
                        paragraphOffset = 0,
                        translationKey = tKey,
                        text = trText,
                        annotated = buildBaseAnnotated(
                            text = trText,
                            format = null,
                            links = emptyList(),
                            linkColor = linkColor,
                            chineseFamily = if (isHeading) null else zhFamily,
                            latinFamily = if (isHeading) null else latinFamily,
                            baseFontSizeSp = blockFontSp,
                            baseColor = trColor,
                            surfaceColor = surfaceColor,
                        ),
                        style = TextStyle(
                            fontFamily = trFont,
                            fontSize = blockFontSp.sp,
                            lineHeight = blockLineSp.sp,
                            fontWeight = effectiveWeight,
                            color = trColor,
                            textAlign = effectiveTextAlign,
                            textIndent = TextIndent(firstLine = if (shouldIndent && !resumed) indentSp else 0.sp),
                        ),
                        links = emptyList(),
                        layer = HighlightAnchorLayer.TRANSLATION,
                        selectable = true,
                            layoutMode = trEngine.mode,
                        hyphenLanguage = trEngine.hyphenLang,
                        multilingualLang = trEngine.multilingualLang,
                        languageTag = trEngine.languageTag,
                        firstLineIndentFactor = if (shouldIndent) 2f else 0f,
                        softBreakIndentFactor = if (shouldIndent) 2f else 0f,
                        continues = continues,
                        resumed = resumed,
                        chineseFamily = if (isHeading) null else zhFamily,
                        latinFamily = if (isHeading) null else latinFamily,
                        surfaceColor = surfaceColor,
                        sourceLength = if (translationDisplay == TranslationDisplayMode.REPLACE) raw.length else null,
                        lineHeightMultiplier = lineRatio,
                        isHeading = isHeading,
                        bodyFont = bodyFonts.resolveBodyFont(targetDecision, kind),
                        blockKind = kind,
                        alignment = align,
                        gapAfterPxFactor = paragraphGapFactor,
                    )
                }
            }
        }
    }

    // 4. Back matter (End Notes & Afterword — localized headings matching Android)
    if (includeEndNotes && chapter.endNotes.isNotBlank()) {
        appendNoteGroup(
            heading = if (isChinese) "章末注释" else "Chapter End Notes",
            headingKind = BlockKind.SectionLabel,
            prefix = "endnote",
            paragraphs = chapter.endNotesParagraphs,
            linkGroups = chapter.endNoteLinks,
            sectionFormats = chapter.endNoteFormatting,
        )
    }
    if (includeAfterword && chapter.afterword.isNotBlank()) {
        appendNoteGroup(
            heading = if (isChinese) "后记" else "Afterword",
            headingKind = BlockKind.NoteHeading,
            prefix = "afterword",
            paragraphs = chapter.afterwordParagraphs,
            linkGroups = chapter.afterwordLinks,
            sectionFormats = chapter.afterwordFormatting,
        )
    }

    return out
}

private fun ParagraphFormat.sliceRange(start: Int, end: Int): ParagraphFormat = copy(
    runs = runs.mapNotNull { r ->
        val s = maxOf(r.start, start)
        val e = minOf(r.end, end)
        if (e <= s) null else r.copy(start = s - start, end = e - start)
    },
    links = links.mapNotNull { l ->
        val s = maxOf(l.start, start)
        val e = minOf(l.end, end)
        if (e <= s) null else l.copy(start = s - start, end = e - start)
    },
)

/**
 * Resolves a paragraph's translation, supporting both standard `"ch:idx"` keys
 * and chunked `"ch:idx@start-end"` keys for very long paragraphs.
 */
private fun resolveParagraphTranslation(
    chapterIndex: Int,
    paragraphIndex: Int,
    raw: String,
    translations: Map<String, ParagraphTranslation>,
): ParagraphTranslation? {
    val direct = translations["$chapterIndex:$paragraphIndex"]
    if (direct != null) return direct
    if (raw.length <= CHAPTER_SLICE_TARGET_CHARS) return null
    val prefix = "$chapterIndex:$paragraphIndex@"
    val chunks = translations.entries
        .filter { it.key.startsWith(prefix) }
        .sortedBy { it.key.substringAfter('@').substringBefore('-').toIntOrNull() ?: 0 }
    if (chunks.isEmpty()) return null
    val joined = chunks.mapNotNull { it.value.text?.takeIf(String::isNotBlank) }.joinToString("")
    return if (joined.isNotBlank()) {
        ParagraphTranslation(text = joined)
    } else if (chunks.any { it.value.loading }) {
        ParagraphTranslation(loading = true)
    } else {
        chunks.firstOrNull { !it.value.error.isNullOrBlank() }?.value
    }
}

// ---------------------------------------------------------------------------
// Pixel-exact Line-Level Measurement + PageBreaker Pagination
// ---------------------------------------------------------------------------

internal sealed interface MeasuredItem {
    val item: ReaderItem

    data class MeasuredText(
        override val item: ReaderItem.TextBlock,
        val layout: ReaderBlockLayout,
        val gapAfterPx: Int,
    ) : MeasuredItem

    data class MeasuredAtomic(
        override val item: ReaderItem,
        val heightPx: Int,
        val gapAfterPx: Int,
    ) : MeasuredItem
}

internal sealed interface PageSlice {
    val item: ReaderItem
    val heightPx: Int
    val gapAfterPx: Int

    data class TextSlice(
        val measured: MeasuredItem.MeasuredText,
        val startLine: Int,
        val endLine: Int, // inclusive
        val topPx: Float,
        val bottomPx: Float,
        override val gapAfterPx: Int,
    ) : PageSlice {
        override val item: ReaderItem.TextBlock get() = measured.item
        override val heightPx: Int get() = ceil(bottomPx - topPx).toInt().coerceAtLeast(1)
        val displayCharStart: Int get() = measured.layout.getLineStart(startLine)
        val displayCharEnd: Int get() = measured.layout.getLineEnd(endLine)
        /** Paragraph-global source char start/end of this slice. */
        val charStart: Int get() = item.toGlobalOffset(displayCharStart)
        val charEnd: Int get() = item.toGlobalOffset(displayCharEnd)
    }

    data class AtomicSlice(
        val measured: MeasuredItem.MeasuredAtomic,
    ) : PageSlice {
        override val item: ReaderItem get() = measured.item
        override val heightPx: Int get() = measured.heightPx
        override val gapAfterPx: Int get() = measured.gapAfterPx
    }
}

internal data class PaginatedPage(
    val slices: List<PageSlice>,
) {
    val firstParagraphIndex: Int
        get() = slices.firstOrNull { it.item.paragraphIndex >= 0 }?.item?.paragraphIndex ?: 0

    val firstCharOffset: Int
        get() {
            val first = slices.firstOrNull { it.item.paragraphIndex >= 0 }
            return if (first is PageSlice.TextSlice) first.charStart else 0
        }

    fun translationKeys(): Set<String> = buildSet {
        slices.forEach { slice ->
            slice.item.translationKey?.let(::add)
        }
    }

    /**
     * Layer-agnostic variant for the unified selection index: returns the nearest selectable
     * text block key plus its block-local char offset. [preferredLayer] only narrows candidates
     * when both original and translation blocks overlap at the touch point.
     */
    fun resolveSelectionTarget(pagePos: Offset, preferredLayer: HighlightAnchorLayer?): Pair<String, Int>? {
        fun nearest(onlyLayer: HighlightAnchorLayer?): Triple<PageSlice.TextSlice, Float, Float>? {
            var cursorY = 0f
            var bestSlice: PageSlice.TextSlice? = null
            var bestTopY = 0f
            var bestDist = Float.MAX_VALUE
            for (slice in slices) {
                val h = slice.heightPx.toFloat()
                val gap = slice.gapAfterPx.toFloat()
                if (slice is PageSlice.TextSlice &&
                    slice.item.selectable &&
                    slice.item.paragraphIndex >= 0 &&
                    slice.item.text.isNotEmpty() &&
                    (onlyLayer == null || slice.item.layer == onlyLayer)
                ) {
                    val bottomY = cursorY + h
                    val dist = when {
                        pagePos.y < cursorY -> cursorY - pagePos.y
                        pagePos.y > bottomY -> pagePos.y - bottomY
                        else -> 0f
                    }
                    if (dist < bestDist) {
                        bestDist = dist
                        bestSlice = slice
                        bestTopY = cursorY
                    }
                }
                cursorY += h + gap
            }
            val target = bestSlice ?: return null
            return Triple(target, bestTopY, 0f)
        }
        val hit = nearest(preferredLayer) ?: nearest(null) ?: return null
        val (target, bestTopY, _) = hit
        val localY = (pagePos.y - bestTopY).coerceIn(0f, target.heightPx.toFloat())
        val fullPos = Offset(pagePos.x.coerceAtLeast(0f), localY + target.topPx)
        val dispOff = target.measured.layout.getOffsetForPosition(fullPos)
            .coerceIn(target.displayCharStart, target.displayCharEnd)
        return target.item.key to dispOff
    }

    /** Vertical Y offset (px) of [sliceIndex] from top of the page. */
    fun topYOfSlice(sliceIndex: Int): Float {
        var y = 0f
        for (i in 0 until sliceIndex.coerceAtMost(slices.size)) {
            y += slices[i].heightPx + slices[i].gapAfterPx
        }
        return y
    }

    /**
     * Top-of-page semantic content anchor (matching Android `ReaderPageView.currentContentAnchor`),
     * proportionally scaling `sourceOffset` in REPLACE mode.
     */
    fun topPageAnchor(chapterIndex: Int): ReaderContentAnchor {
        val firstSlice = slices.firstOrNull()
        if (firstSlice is PageSlice.AtomicSlice && firstSlice.item.paragraphIndex >= 0) {
            return ReaderContentAnchor(
                key = "$chapterIndex:${firstSlice.item.paragraphIndex}",
                translated = false,
                offset = 0,
            )
        }
        val topSlice = slices.firstOrNull { it.item.translationKey != null || it.item.paragraphIndex >= 0 }
        if (topSlice is PageSlice.TextSlice) {
            val isTr = topSlice.item.layer == HighlightAnchorLayer.TRANSLATION
            val key = topSlice.item.translationKey ?: "$chapterIndex:${topSlice.item.paragraphIndex.coerceAtLeast(0)}"
            val localOff = topSlice.displayCharStart
            val srcOff = if (!isTr) {
                localOff
            } else {
                topSlice.item.sourceLength?.let { srcLen ->
                    scaleProportionalOffset(localOff, topSlice.item.text.length, srcLen)
                } ?: 0
            }
            return ReaderContentAnchor(
                key = key,
                translated = isTr,
                offset = localOff,
                sourceOffset = srcOff,
            )
        }
        val p = firstParagraphIndex.coerceAtLeast(0)
        return ReaderContentAnchor(key = "$chapterIndex:$p", translated = false, offset = firstCharOffset)
    }

    /**
     * Original-text `(paragraphIndex, globalCharOffset)` for durable progress persistence
     * (exact 1:1 match with Android `sourceProgressAt`):
     * - Body paragraph slice -> `(para, partStart + sourceOffset)`
     * - Front matter (title / summary / author notes) -> `(0, 0)`
     * - Back matter (end notes / afterword) -> end of preceding body paragraph
     * - Image / audio body block -> `(paragraphIndex, 0)`
     */
    fun sourceProgress(chapterIndex: Int, allItems: List<ReaderItem> = emptyList()): Pair<Int, Int> {
        val firstSlice = slices.firstOrNull() ?: return 0 to 0
        val firstItem = firstSlice.item
        if (firstSlice is PageSlice.AtomicSlice && firstItem.paragraphIndex >= 0) {
            return firstItem.paragraphIndex to 0
        }
        if (firstSlice is PageSlice.TextSlice) {
            val item = firstSlice.item
            val tKey = item.translationKey
            val para = tKey?.let(::contentKeyParagraph)
            if (para != null) {
                val isTr = item.layer == HighlightAnchorLayer.TRANSLATION
                val localOff = firstSlice.displayCharStart
                val srcOff = if (!isTr) {
                    localOff
                } else {
                    item.sourceLength?.let { srcLen ->
                        scaleProportionalOffset(localOff, item.text.length, srcLen)
                    } ?: 0
                }
                return para to (srcOff + contentKeyParagraphStart(tKey))
            }
            if (item.paragraphIndex >= 0 && !item.isNoteSurface) {
                return item.paragraphIndex to 0
            }
            return precedingBodyEndPosition(allItems, item.key)
        }
        return precedingBodyEndPosition(allItems, firstItem.key)
    }

    /**
     * Mid-page semantic content anchor (exact 1:1 match with Android `ReaderPageView.midPageContentAnchor`):
     * picks `middle = (lines.size - 1) / 2`, scans outward preferring body lines, and skips
     * leading whitespace and `\uFFFC` image placeholders.
     */
    fun midPageAnchor(chapterIndex: Int): ReaderContentAnchor? {
        data class VisualLine(val slice: PageSlice.TextSlice, val line: Int, val isBody: Boolean)
        val lines = ArrayList<VisualLine>(32)
        for (slice in slices) {
            if (slice is PageSlice.TextSlice) {
                val tKey = slice.item.translationKey
                if (tKey != null) {
                    val isBody = contentKeyParagraph(tKey) != null
                    for (l in slice.startLine..slice.endLine) {
                        lines += VisualLine(slice, l, isBody)
                    }
                }
            }
        }
        if (lines.isEmpty()) return null
        val middle = (lines.size - 1) / 2
        val maxDist = lines.size - 1

        fun anchorOf(vl: VisualLine, bodyOnly: Boolean): ReaderContentAnchor? {
            val s = vl.slice
            if (bodyOnly && !vl.isBody) return null
            val layout = s.measured.layout
            val text = s.item.text
            val end = layout.getLineEnd(vl.line).coerceAtMost(text.length)
            var off = layout.getLineStart(vl.line).coerceIn(0, end)
            while (off < end) {
                val c = text[off]
                if (!c.isWhitespace() && c != '\uFFFC') {
                    val isTr = s.item.layer == HighlightAnchorLayer.TRANSLATION
                    val srcOff = if (!isTr) off else {
                        s.item.sourceLength?.let { srcLen ->
                            scaleProportionalOffset(off, text.length, srcLen)
                        } ?: 0
                    }
                    return ReaderContentAnchor(
                        key = s.item.translationKey!!,
                        translated = isTr,
                        offset = off,
                        sourceOffset = srcOff,
                    )
                }
                off++
            }
            return null
        }

        for (bodyOnly in booleanArrayOf(true, false)) {
            for (d in 0..maxDist) {
                lines.getOrNull(middle + d)?.let { anchorOf(it, bodyOnly) }?.let { return it }
                if (d != 0) {
                    lines.getOrNull(middle - d)?.let { anchorOf(it, bodyOnly) }?.let { return it }
                }
            }
        }
        return null
    }
}

/**
 * Exact 1:1 port of Android `ReaderPaging.lastContentPage`: returns the last page containing
 * any non-whitespace character or atomic object.
 */
internal fun lastContentPage(pages: List<PaginatedPage>): Int {
    for (p in pages.indices.reversed()) {
        val page = pages[p]
        val hasContent = page.slices.any { slice ->
            when (slice) {
                is PageSlice.AtomicSlice -> true
                is PageSlice.TextSlice -> {
                    val text = slice.item.text
                    val from = slice.displayCharStart.coerceIn(0, text.length)
                    val to = slice.displayCharEnd.coerceIn(from, text.length)
                    var found = false
                    var i = from
                    while (i < to) {
                        if (!text[i].isWhitespace()) {
                            found = true
                            break
                        }
                        i++
                    }
                    found
                }
            }
        }
        if (hasContent) return p
    }
    return 0
}

/**
 * Matches Android `ReaderTranslationScope.sourceProgressAt` fallback for non-body sections:
 * returns `(0, 0)` for front matter (title / summary / author notes) and the end of the last
 * preceding body paragraph for back matter (end notes / afterword).
 */
internal fun precedingBodyEndPosition(items: List<ReaderItem>, beforeItemKey: String): Pair<Int, Int> {
    val idx = items.indexOfFirst { it.key == beforeItemKey }
    if (idx <= 0) return 0 to 0
    for (i in (idx - 1) downTo 0) {
        val item = items[i]
        if (item.paragraphIndex < 0) continue
        if (item is ReaderItem.TextBlock && item.isNoteSurface) continue
        val tKey = item.translationKey
        if (item is ReaderItem.TextBlock && item.layer == HighlightAnchorLayer.ORIGINAL && !item.isAudioBlock) {
            val para = tKey?.let(::contentKeyParagraph) ?: item.paragraphIndex
            val start = tKey?.let(::contentKeyParagraphStart) ?: item.paragraphOffset
            val end = (item.text.length - 1).coerceAtLeast(0)
            return para to (start + end)
        }
        if (item is ReaderItem.TextBlock && item.layer == HighlightAnchorLayer.TRANSLATION && item.sourceLength != null) {
            val para = tKey?.let(::contentKeyParagraph) ?: item.paragraphIndex
            val start = tKey?.let(::contentKeyParagraphStart) ?: 0
            val end = (item.sourceLength - 1).coerceAtLeast(0)
            return para to (start + end)
        }
        if (item is ReaderItem.ImageBlock || (item is ReaderItem.TextBlock && item.isAudioBlock)) {
            return item.paragraphIndex to 0
        }
    }
    return 0 to 0
}

internal fun ReaderItem.isBodyContentItem(): Boolean =
    paragraphIndex >= 0 && (this !is ReaderItem.TextBlock || !isNoteSurface)

/**
 * Exact 1:1 port of Android `ReaderTextComposer.jumpDisplayOffset`: resolves a
 * [ReaderDestination.SourcePosition] (including its [ReaderJumpAnchor] layer/piece/profile)
 * to `(itemIndex, localCharOffset)`.
 */
internal fun resolveJumpTargetInItems(
    items: List<ReaderItem>,
    destination: ReaderDestination.SourcePosition,
    currentProfile: String,
    originalParagraphs: List<String> = emptyList(),
): Pair<Int, Int>? {
    val anchor = destination.anchor
    val piece = anchor.translatedPiece
    val primaryIdx = items.indexOfFirst {
        it is ReaderItem.TextBlock && !it.isNoteSurface && !it.isAudioBlock && it.paragraphIndex == destination.paragraph
    }
    val primary = items.getOrNull(primaryIdx) as? ReaderItem.TextBlock
    if (anchor.layer == HighlightAnchorLayer.TRANSLATION || piece != null) {
        val allowTr = anchor.layer != HighlightAnchorLayer.ORIGINAL ||
            primary?.layer == HighlightAnchorLayer.TRANSLATION
        if (allowTr) {
            val trIdx = items.indexOfFirst {
                it is ReaderItem.TextBlock &&
                    !it.isNoteSurface &&
                    it.layer == HighlightAnchorLayer.TRANSLATION &&
                    it.paragraphIndex == destination.paragraph &&
                    (piece == null || it.translationKey.orEmpty().substringAfter('@', "") == piece.chunk.removePrefix("@"))
            }.takeIf { it >= 0 } ?: items.indexOfFirst {
                it is ReaderItem.TextBlock &&
                    !it.isNoteSurface &&
                    it.layer == HighlightAnchorLayer.TRANSLATION &&
                    it.paragraphIndex == destination.paragraph
            }
            val trBlock = items.getOrNull(trIdx) as? ReaderItem.TextBlock
            if (trBlock != null && trBlock.text.isNotEmpty()) {
                val len = trBlock.text.length
                val local = if (piece != null) {
                    val expected = if (piece.profile == currentProfile) piece.startOffset else -1
                    locateExcerpt(trBlock.text, piece.quote, expected, piece.beforeText, piece.afterText)
                } else {
                    null
                } ?: run {
                    val saved = anchor.translationOffset
                    if (piece == null && saved != null &&
                        anchor.translationProfile.isNotEmpty() &&
                        anchor.translationProfile == currentProfile
                    ) {
                        saved.coerceIn(0, len)
                    } else {
                        val srcLen = trBlock.sourceLength
                            ?: originalParagraphs.getOrNull(destination.paragraph)?.trim()?.length
                            ?: 0
                        if (srcLen > 0) {
                            val origStart = contentKeyParagraphStart(trBlock.translationKey.orEmpty())
                            val localSrc = (destination.offset - origStart).coerceAtLeast(0)
                            scaleJumpOffset(localSrc, srcLen, len)
                        } else {
                            saved?.coerceIn(0, len) ?: 0
                        }
                    }
                }
                return trIdx to local.coerceIn(0, (len - 1).coerceAtLeast(0))
            }
        }
    }
    // Original layer (or fallback): find the body slice/item covering destination.offset.
    val exactIdx = items.indexOfFirst {
        if (it !is ReaderItem.TextBlock || it.isNoteSurface || it.isAudioBlock || it.paragraphIndex != destination.paragraph) {
            return@indexOfFirst false
        }
        val origStart = if (it.layer == HighlightAnchorLayer.TRANSLATION) {
            contentKeyParagraphStart(it.translationKey.orEmpty())
        } else {
            it.paragraphOffset
        }
        val origLen = (it.sourceLength ?: it.text.length).coerceAtLeast(1)
        destination.offset >= origStart && destination.offset < origStart + origLen
    }.takeIf { it >= 0 }
        ?: items.indexOfFirst { it.isBodyContentItem() && it.paragraphIndex == destination.paragraph }.takeIf { it >= 0 }
        ?: items.indexOfFirst { it.isBodyContentItem() && it.paragraphIndex >= destination.paragraph }
    if (exactIdx < 0) return null
    val target = items[exactIdx]
    if (target !is ReaderItem.TextBlock) return exactIdx to 0
    val origStart = if (target.layer == HighlightAnchorLayer.TRANSLATION) {
        contentKeyParagraphStart(target.translationKey.orEmpty())
    } else {
        target.paragraphOffset
    }
    val localSrc = (destination.offset - origStart).coerceAtLeast(0)
    val localDisp = if (target.layer == HighlightAnchorLayer.TRANSLATION && target.sourceLength != null) {
        scaleJumpOffset(localSrc, target.sourceLength, target.text.length)
            .coerceIn(0, (target.text.length - 1).coerceAtLeast(0))
    } else {
        localSrc.coerceIn(0, (target.text.length - 1).coerceAtLeast(0))
    }
    return exactIdx to localDisp
}

/** Matches Android `ReaderTextComposer.scaleOffset` rounding for jump/display offset conversion. */
private fun scaleJumpOffset(offset: Int, fromLength: Int, toLength: Int): Int =
    if (fromLength <= 0 || toLength <= 0) 0
    else (offset.toFloat() * toLength / fromLength).roundToInt().coerceIn(0, toLength)

/** Proportional character offset mapping matching Android `ReaderTranslationScope.scaleContentOffset`. */
internal fun scaleProportionalOffset(offset: Int, fromLength: Int, toLength: Int): Int =
    if (fromLength <= 1 || toLength <= 1) 0
    else ((offset.coerceIn(0, fromLength - 1).toLong() * (toLength - 1)) / (fromLength - 1)).toInt()

/**
 * Exact set of translation keys belonging to [slice] (matching Android `ChapterSlice.relevantTranslationKeys`).
 */
internal fun relevantSliceTranslationKeys(
    chapter: Chapter,
    slice: ChapterSlice?,
): Set<String>? {
    if (slice == null) return null
    val out = HashSet<String>(slice.parts.size + 16)
    val ch = chapter.index
    if (slice.includesTitle) out += "$ch:title"
    if (slice.includesSummary) {
        chapter.summaryParagraphs.indices.forEach { out += "$ch:summary:$it" }
    }
    if (slice.includesNotes) {
        chapter.notesParagraphs.indices.forEach { out += "$ch:note:$it" }
    }
    slice.parts.forEach { part ->
        val fullLen = chapter.paragraphs.getOrNull(part.paragraphIndex)?.length ?: 0
        val isPartial = part.start > 0 || part.end < fullLen
        out += if (isPartial) "$ch:${part.paragraphIndex}@${part.start}-${part.end}" else "$ch:${part.paragraphIndex}"
    }
    if (slice.includesEndNotes) {
        chapter.endNotesParagraphs.indices.forEach { out += "$ch:endnote:$it" }
    }
    if (slice.includesAfterword) {
        chapter.afterwordParagraphs.indices.forEach { out += "$ch:afterword:$it" }
    }
    return out
}

/**
 * Computes a deterministic content fingerprint over ONLY [relevantKeys] (or all entries if null),
 * matching Android `ReaderPageView.submit`: ignores map reference churn and ignores translations
 * belonging to other slices.
 */
internal fun translationContentSignature(
    translations: Map<String, ParagraphTranslation>,
    translationEnabled: Boolean,
    relevantKeys: Set<String>?,
): Long {
    if (!translationEnabled || translations.isEmpty()) return 0L
    var sig = 17L
    var count = 0
    for ((key, value) in translations) {
        if (relevantKeys != null && key !in relevantKeys) continue
        val txt = value.text?.trim()
        if (txt.isNullOrEmpty()) continue
        // Order-independent mixing so HashMap iteration order never causes spurious rebuilds.
        val entryHash = key.hashCode().toLong() * 31L + txt.hashCode().toLong()
        sig = sig xor (entryHash * -7046029254386353131L)
        count++
    }
    return sig * 31L + count
}

internal data class LineAtom(
    val measuredIndex: Int,
    val lineIndex: Int, // -1 for atomic item
    val topY: Int,
    val bottomY: Int,
    val isLastOfItem: Boolean,
)

/**
 * Measures a single [ReaderItem.TextBlock] using exact Android-matching engines:
 *  - `ENGLISH_KP` -> [PlannedEnglishBlockLayout] (all 5 alignments + HarfBuzz advances + hyphen ink),
 *  - `MIXED_CJK` / `MULTILINGUAL` -> [PlannedMixedBlockLayout] (shared `PunctuationMetrics` + `edgeDelta`),
 *  - `SKIA` (or fallback) -> Compose `TextMeasurer` with platform-exact natural line height.
 */
internal fun measureTextBlock(
    item: ReaderItem.TextBlock,
    textMeasurer: TextMeasurer,
    wordCache: WordMeasureCache,
    contentWidthPx: Int,
    fontScalePxPerSp: Float,
    platformContext: PlatformContext?,
    baseFontSizePx: Float = item.style.fontSize.value * fontScalePxPerSp,
    onCheckCancelled: () -> Unit = {},
): ReaderBlockLayout {
    onCheckCancelled()
    val blockFontPx = item.style.fontSize.value * fontScalePxPerSp
    val naturalBodyH = wordCache.naturalLineHeight(item.bodyFont, baseFontSizePx)
    val blockLineHPx = ReaderType.lineHeightOf(
        kind = item.blockKind,
        fontPx = baseFontSizePx,
        bodyLineHeightPx = naturalBodyH * item.lineHeightMultiplier,
    )
    val indentPx = item.firstLineIndentFactor * blockFontPx
    val softBreakPx = item.softBreakIndentFactor * blockFontPx

    when (item.layoutMode) {
        LayoutEngineMode.ENGLISH_KP -> {
            val planned = runCatching {
                PlannedEnglishBlockLayout.buildOrNull(
                    text = item.text,
                    baseStyle = item.style,
                    bodyFont = item.bodyFont,
                    blockKind = item.blockKind,
                    alignment = item.alignment,
                    format = item.format,
                    links = item.links,
                    linkColor = Color(LINK_DAY),
                    surfaceColor = item.surfaceColor,
                    contentWidthPx = contentWidthPx.toFloat(),
                    firstLineIndentPx = indentPx,
                    softBreakIndentPx = softBreakPx,
                    fontSizePx = blockFontPx,
                    lineHeightPx = blockLineHPx,
                    cache = wordCache,
                    platformContext = platformContext,
                    hyphenLanguage = item.hyphenLanguage,
                    languageTag = item.languageTag,
                    continues = item.continues,
                    lineHeightMultiplier = item.lineHeightMultiplier,
                )
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            if (planned != null) return planned
        }

        LayoutEngineMode.MIXED_CJK,
        LayoutEngineMode.MULTILINGUAL -> {
            val planned = runCatching {
                PlannedMixedBlockLayout.buildOrNull(
                    text = item.text,
                    baseStyle = item.style,
                    bodyFont = item.bodyFont,
                    blockKind = item.blockKind,
                    format = item.format,
                    links = item.links,
                    linkColor = Color(LINK_DAY),
                    surfaceColor = item.surfaceColor,
                    contentWidthPx = contentWidthPx.toFloat(),
                    firstLineIndentPx = indentPx,
                    softBreakIndentPx = softBreakPx,
                    fontSizePx = blockFontPx,
                    lineHeightPx = blockLineHPx,
                    cache = wordCache,
                    platformContext = platformContext,
                    multilingualLang = if (item.layoutMode == LayoutEngineMode.MULTILINGUAL) item.multilingualLang else null,
                    languageTag = item.languageTag,
                    continues = item.continues,
                    resumed = item.resumed,
                    lineHeightMultiplier = item.lineHeightMultiplier,
                )
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            if (planned != null) return planned
        }

        LayoutEngineMode.SKIA -> Unit
    }
    // Align Skia fallback line height with Android's natural font metrics * lineHeightMultiplier.
    val skiaLineSp = blockLineHPx / fontScalePxPerSp.coerceAtLeast(0.1f)
    val resolvedSkiaStyle = item.style.copy(lineHeight = skiaLineSp.sp)
    // Skia fallback (headings, preformatted, CENTER/RIGHT CJK, or unsupported/RTL scripts):
    // preserve Android's virtual 2em soft-break continuation indent via IndentedSkiaBlockLayout.
    if (item.softBreakIndentFactor > 0f && item.text.indexOf('\n') >= 0) {
        val softBreaks = item.text.indices.filter { shouldIndentAfterSoftBreak(item.text, it) }
        if (softBreaks.isNotEmpty()) {
            val indentStr = "\u3000\u3000"
            val srcLen = item.text.length
            val dispLen = srcLen + softBreaks.size * indentStr.length
            val srcToDisp = IntArray(srcLen + 1)
            val dispToSrc = IntArray(dispLen + 1)
            val breakSet = softBreaks.toHashSet()
            val adaptedAnnotated = buildAnnotatedString {
                var d = 0
                for (s in 0 until srcLen) {
                    srcToDisp[s] = d
                    append(item.text[s])
                    dispToSrc[d] = s
                    d++
                    if (s in breakSet) {
                        append(indentStr)
                        for (k in indentStr.indices) {
                            dispToSrc[d] = (s + 1).coerceAtMost(srcLen)
                            d++
                        }
                    }
                }
                srcToDisp[srcLen] = d
                dispToSrc[d] = srcLen
                item.annotated.spanStyles.forEach { range ->
                    val ns = srcToDisp[range.start.coerceIn(0, srcLen)]
                    val ne = srcToDisp[range.end.coerceIn(0, srcLen)]
                    if (ne > ns) addStyle(range.item, ns, ne)
                }
                item.annotated.getStringAnnotations(0, srcLen).forEach { ann ->
                    val ns = srcToDisp[ann.start.coerceIn(0, srcLen)]
                    val ne = srcToDisp[ann.end.coerceIn(0, srcLen)]
                    if (ne > ns) addStringAnnotation(ann.tag, ann.item, ns, ne)
                }
            }
            val skiaLayout = textMeasurer.measure(
                text = adaptedAnnotated,
                style = resolvedSkiaStyle,
                constraints = Constraints.fixedWidth(contentWidthPx),
            )
            return IndentedSkiaBlockLayout(srcLen, SkiaTextBlockLayout(skiaLayout, textMeasurer), srcToDisp, dispToSrc)
        }
    }
    // Always use Constraints.fixedWidth(contentWidthPx) so short paragraphs with TextIndent
    // or TextAlign.Center/End never shrink to narrow intrinsic width and wrap prematurely.
    val skiaLayout = textMeasurer.measure(
        text = item.annotated,
        style = resolvedSkiaStyle,
        constraints = Constraints.fixedWidth(contentWidthPx),
    )
    return SkiaTextBlockLayout(skiaLayout, textMeasurer)
}

/**
 * Computes Android-matching chapter-wide `inkDescent` over `SYSTEM` + all body fonts present
 * (exact port of Android `ReaderTextComposer.inkDescentOf`).
 */
internal fun chapterInkDescentPx(
    items: List<ReaderItem>,
    wordCache: WordMeasureCache,
    baseFontSizePx: Float,
): Int {
    val budgetHalf = ceil(baseFontSizePx * ReaderInk.budgetRatio / 2f).toInt()
    val fonts = LinkedHashSet<ReaderBodyFont>(4).apply {
        add(ReaderBodyFont.SYSTEM)
        for (item in items) {
            if (item is ReaderItem.TextBlock && item.bodyFont != ReaderBodyFont.SYSTEM) {
                add(item.bodyFont)
            }
        }
    }
    var maxDescent = 0
    for (font in fonts) {
        val m = wordCache.fontMetrics(
            org.ao3reader.platform.PlatformFontKey(font, baseFontSizePx, bold = false, italic = false),
        )
        val d = ceil(m.descent).toInt() + 1 + budgetHalf
        if (d > maxDescent) maxDescent = d
    }
    return maxDescent
}

/**
 * Computes Android-matching single natural body line height (`naturalFontH * lineHeight`)
 * via [PlatformFontMeter].
 */
internal fun resolveBodyLineHeightPx(
    items: List<ReaderItem>,
    wordCache: WordMeasureCache,
    fallbackFontSizePx: Float,
): Float {
    val ref = items.firstOrNull { it is ReaderItem.TextBlock && it.selectable && !it.isHeading } as? ReaderItem.TextBlock
        ?: items.firstOrNull { it is ReaderItem.TextBlock && !it.isHeading } as? ReaderItem.TextBlock
    if (ref != null) {
        val naturalH = wordCache.naturalLineHeight(ref.bodyFont, fallbackFontSizePx)
        return (naturalH * ref.lineHeightMultiplier).coerceAtLeast(1f)
    }
    return ceil(fallbackFontSizePx * 1.55f).coerceAtLeast(1f)
}

internal fun blockGapPx(item: ReaderItem, bodyLineHeightPx: Float): Int =
    (bodyLineHeightPx * item.gapAfterPxFactor).roundToInt().coerceAtLeast(0)

/** Cached measured chapter state enabling instant viewport-height-only re-pagination (`reapplyViewport`). */
internal class MeasuredChapterLayout(
    val items: List<ReaderItem>,
    val measured: List<MeasuredItem>,
    val atoms: List<LineAtom>,
    val lineTops: IntArray,
    val lineBottoms: IntArray,
    val imageClamped: Boolean,
)

/**
 * Cancellable, time-sliced measurement matching Android `CompositeTextLayout` geometry:
 *  - Chapter-wide `inkDescent` matching `ReaderTextComposer.inkDescentOf`.
 *  - Per-block `gapPx = blockLineHeightPx.roundToInt().coerceAtLeast(1)`.
 *  - Integer block-top accumulation `cursorY = blockTopY + layout.getLineBottom(last).roundToInt() + gapPx`
 *    (zero cumulative per-line `ceil` drift!).
 */
internal suspend fun measureChapterItemsSuspend(
    items: List<ReaderItem>,
    fontFamilyResolver: FontFamily.Resolver,
    density: Density,
    layoutDirection: LayoutDirection,
    contentWidthPx: Int,
    contentHeightPx: Int,
    fontSizePx: Float,
    fontScalePxPerSp: Float,
    platformContext: PlatformContext?,
): MeasuredChapterLayout {
    if (items.isEmpty() || contentWidthPx <= 0 || contentHeightPx <= 0) {
        return MeasuredChapterLayout(items, emptyList(), emptyList(), IntArray(0), IntArray(0), false)
    }
    val measurer = TextMeasurer(
        defaultFontFamilyResolver = fontFamilyResolver,
        defaultDensity = density,
        defaultLayoutDirection = layoutDirection,
        cacheSize = 256,
    )
    val dens = density.density
    val maxImgHeight = (contentHeightPx * 0.90f).roundToInt().coerceAtLeast(120)
    val defaultImgHeight = (contentWidthPx * 0.75f).roundToInt().coerceAtMost(maxImgHeight)
    val hrHeight = (24f * dens).roundToInt()
    val coroutineContext = currentCoroutineContext()
    val wordCache = WordMeasureCache(
        measurer,
        platformContext,
        onCheckCancelled = { coroutineContext.ensureActive() },
    )
    try {
        val inkDescent = chapterInkDescentPx(items, wordCache, fontSizePx)
        val fallbackBodyLineH = resolveBodyLineHeightPx(items, wordCache, fontSizePx)

        val measured = ArrayList<MeasuredItem>(items.size)
        val atoms = ArrayList<LineAtom>(items.size * 3)
        var cursorY = 0
        var imageClamped = false
        var sliceStart = TimeSource.Monotonic.markNow()

        for (idx in items.indices) {
            currentCoroutineContext().ensureActive()
            if (idx > 0 && sliceStart.elapsedNow().inWholeMilliseconds >= 6L) {
                yield()
                sliceStart = TimeSource.Monotonic.markNow()
            }
            val item = items[idx]
            when (item) {
                is ReaderItem.TextBlock -> {
                    val layout = measureTextBlock(
                        item = item,
                        textMeasurer = measurer,
                        wordCache = wordCache,
                        contentWidthPx = contentWidthPx,
                        fontScalePxPerSp = fontScalePxPerSp,
                        platformContext = platformContext,
                        baseFontSizePx = fontSizePx,
                        onCheckCancelled = { coroutineContext.ensureActive() },
                    )
                    val blockNaturalH = wordCache.naturalLineHeight(item.bodyFont, fontSizePx)
                    val blockLineH = ReaderType.lineHeightOf(
                        kind = item.blockKind,
                        fontPx = fontSizePx,
                        bodyLineHeightPx = blockNaturalH * item.lineHeightMultiplier,
                    )
                    val gapPx = blockLineH.roundToInt().coerceAtLeast(1)
                    measured += MeasuredItem.MeasuredText(item, layout, gapPx)
                    val count = layout.lineCount
                    if (count > 0) {
                        val blockTopY = cursorY
                        for (line in 0 until count) {
                            if (line and 0xFF == 0) coroutineContext.ensureActive()
                            val topY = blockTopY + layout.getLineTop(line).roundToInt()
                            val lineBottomY = blockTopY + layout.getLineBottom(line).roundToInt()
                            val inkBottomY = blockTopY + layout.getLineBaseline(line).roundToInt() + inkDescent
                            atoms += LineAtom(
                                measuredIndex = idx,
                                lineIndex = line,
                                topY = topY,
                                bottomY = maxOf(lineBottomY, inkBottomY),
                                isLastOfItem = line == count - 1,
                            )
                        }
                        cursorY = blockTopY + layout.getLineBottom(count - 1).roundToInt() + gapPx
                    }
                }

                is ReaderItem.HorizontalRule -> {
                    val gapPx = blockGapPx(item, fallbackBodyLineH)
                    measured += MeasuredItem.MeasuredAtomic(item, hrHeight, gapPx)
                    atoms += LineAtom(idx, -1, cursorY, cursorY + hrHeight, isLastOfItem = true)
                    cursorY += hrHeight + gapPx
                }

                is ReaderItem.ImageBlock -> {
                    val gapPx = blockGapPx(item, fallbackBodyLineH)
                    val box = readerImageBox(item.image, contentWidthPx, contentHeightPx)
                    if (box.clamped) imageClamped = true
                    val aspectH = box.heightPx
                    measured += MeasuredItem.MeasuredAtomic(item, aspectH, gapPx)
                    atoms += LineAtom(idx, -1, cursorY, cursorY + aspectH, isLastOfItem = true)
                    cursorY += aspectH + gapPx
                }
            }
        }

        currentCoroutineContext().ensureActive()
        val lineTops = IntArray(atoms.size) { atoms[it].topY }
        val lineBottoms = IntArray(atoms.size) { atoms[it].bottomY }
        return MeasuredChapterLayout(items, measured, atoms, lineTops, lineBottoms, imageClamped)
    } finally {
        // Release the captured coroutine context before layouts can reach draw time.
        wordCache.detachCancellation()
    }
}

internal fun paginateMeasuredLayout(
    measuredLayout: MeasuredChapterLayout,
    contentHeightPx: Int,
): List<PaginatedPage> {
    val atoms = measuredLayout.atoms
    val measured = measuredLayout.measured
    if (atoms.isEmpty() || contentHeightPx <= 0) return emptyList()
    val starts = PageBreaker.pageStarts(
        lineTops = measuredLayout.lineTops,
        lineBottoms = measuredLayout.lineBottoms,
        contentHeight = contentHeightPx,
        bottomGuardPx = 0,
    )
    if (starts.isEmpty()) return emptyList()

    val pages = ArrayList<PaginatedPage>(starts.size)
    for (p in starts.indices) {
        val fromAtom = starts[p]
        val toAtom = if (p + 1 < starts.size) starts[p + 1] else atoms.size
        val slices = ArrayList<PageSlice>()
        var i = fromAtom
        while (i < toAtom) {
            val atom = atoms[i]
            val m = measured[atom.measuredIndex]
            if (m is MeasuredItem.MeasuredText) {
                val startLine = atom.lineIndex
                var endLine = startLine
                var lastAtomOfBlock = atom.isLastOfItem
                var j = i + 1
                while (j < toAtom && atoms[j].measuredIndex == atom.measuredIndex) {
                    endLine = atoms[j].lineIndex
                    lastAtomOfBlock = atoms[j].isLastOfItem
                    j++
                }
                val topPx = m.layout.getLineTop(startLine)
                val bottomPx = m.layout.getLineBottom(endLine)
                val sliceGap = if (lastAtomOfBlock && j < toAtom) m.gapAfterPx else 0
                slices += PageSlice.TextSlice(
                    measured = m,
                    startLine = startLine,
                    endLine = endLine,
                    topPx = topPx,
                    bottomPx = bottomPx,
                    gapAfterPx = sliceGap,
                )
                i = j
            } else if (m is MeasuredItem.MeasuredAtomic) {
                slices += PageSlice.AtomicSlice(m)
                i++
            } else {
                i++
            }
        }
        pages += PaginatedPage(slices)
    }
    return pages
}

/** Yielding variant of [paginateMeasuredLayout] so very long chapters cannot block the UI thread. */
/** Matches the R11 plan: yield + ensureActive roughly every 64 laid-out atoms so cancels land promptly. */
private const val PAGINATE_YIELD_ATOM_INTERVAL = 64

internal suspend fun paginateMeasuredLayoutSuspend(
    measuredLayout: MeasuredChapterLayout,
    contentHeightPx: Int,
): List<PaginatedPage> {
    val atoms = measuredLayout.atoms
    val measured = measuredLayout.measured
    if (atoms.isEmpty() || contentHeightPx <= 0) return emptyList()
    currentCoroutineContext().ensureActive()
    val starts = PageBreaker.pageStarts(
        lineTops = measuredLayout.lineTops,
        lineBottoms = measuredLayout.lineBottoms,
        contentHeight = contentHeightPx,
        bottomGuardPx = 0,
    )
    if (starts.isEmpty()) return emptyList()

    val pages = ArrayList<PaginatedPage>(starts.size)
    var atomsSinceYield = 0
    for (p in starts.indices) {
        currentCoroutineContext().ensureActive()
        val fromAtom = starts[p]
        val toAtom = if (p + 1 < starts.size) starts[p + 1] else atoms.size
        val slices = ArrayList<PageSlice>()
        var i = fromAtom
        while (i < toAtom) {
            if (atomsSinceYield >= PAGINATE_YIELD_ATOM_INTERVAL) {
                yield()
                currentCoroutineContext().ensureActive()
                atomsSinceYield = 0
            }
            val atom = atoms[i]
            atomsSinceYield++
            val m = measured[atom.measuredIndex]
            if (m is MeasuredItem.MeasuredText) {
                val startLine = atom.lineIndex
                var endLine = startLine
                var lastAtomOfBlock = atom.isLastOfItem
                var j = i + 1
                while (j < toAtom && atoms[j].measuredIndex == atom.measuredIndex) {
                    endLine = atoms[j].lineIndex
                    lastAtomOfBlock = atoms[j].isLastOfItem
                    j++
                }
                val topPx = m.layout.getLineTop(startLine)
                val bottomPx = m.layout.getLineBottom(endLine)
                val sliceGap = if (lastAtomOfBlock && j < toAtom) m.gapAfterPx else 0
                slices += PageSlice.TextSlice(
                    measured = m,
                    startLine = startLine,
                    endLine = endLine,
                    topPx = topPx,
                    bottomPx = bottomPx,
                    gapAfterPx = sliceGap,
                )
                i = j
            } else if (m is MeasuredItem.MeasuredAtomic) {
                slices += PageSlice.AtomicSlice(m)
                i++
            } else {
                i++
            }
        }
        pages += PaginatedPage(slices)
    }
    return pages
}

internal suspend fun measureAndPaginateSuspend(
    items: List<ReaderItem>,
    fontFamilyResolver: FontFamily.Resolver,
    density: Density,
    layoutDirection: LayoutDirection,
    contentWidthPx: Int,
    contentHeightPx: Int,
    fontSizePx: Float,
    fontScalePxPerSp: Float,
    platformContext: PlatformContext?,
): List<PaginatedPage> {
    val measured = measureChapterItemsSuspend(
        items = items,
        fontFamilyResolver = fontFamilyResolver,
        density = density,
        layoutDirection = layoutDirection,
        contentWidthPx = contentWidthPx,
        contentHeightPx = contentHeightPx,
        fontSizePx = fontSizePx,
        fontScalePxPerSp = fontScalePxPerSp,
        platformContext = platformContext,
    )
    return paginateMeasuredLayout(measured, contentHeightPx)
}

/**
 * Synchronous measurement & pagination helper matching Android `CompositeTextLayout` geometry.
 */
internal fun measureAndPaginate(
    items: List<ReaderItem>,
    textMeasurer: TextMeasurer,
    contentWidthPx: Int,
    contentHeightPx: Int,
    fontSizePx: Float,
    fontScalePxPerSp: Float,
    density: Float,
    platformContext: PlatformContext?,
): List<PaginatedPage> {
    if (items.isEmpty() || contentWidthPx <= 0 || contentHeightPx <= 0) return emptyList()

    val maxImgHeight = (contentHeightPx * 0.90f).roundToInt().coerceAtLeast(120)
    val defaultImgHeight = (contentWidthPx * 0.75f).roundToInt().coerceAtMost(maxImgHeight)
    val hrHeight = (24f * density).roundToInt()
    val wordCache = WordMeasureCache(textMeasurer, platformContext)
    val inkDescent = chapterInkDescentPx(items, wordCache, fontSizePx)
    val fallbackBodyLineH = resolveBodyLineHeightPx(items, wordCache, fontSizePx)

    val measured = ArrayList<MeasuredItem>(items.size)
    val atoms = ArrayList<LineAtom>(items.size * 3)
    var cursorY = 0
    var imageClamped = false

    items.forEachIndexed { idx, item ->
        when (item) {
            is ReaderItem.TextBlock -> {
                val layout = measureTextBlock(
                    item = item,
                    textMeasurer = textMeasurer,
                    wordCache = wordCache,
                    contentWidthPx = contentWidthPx,
                    fontScalePxPerSp = fontScalePxPerSp,
                    platformContext = platformContext,
                    baseFontSizePx = fontSizePx,
                )
                val blockNaturalH = wordCache.naturalLineHeight(item.bodyFont, fontSizePx)
                val blockLineH = ReaderType.lineHeightOf(
                    kind = item.blockKind,
                    fontPx = fontSizePx,
                    bodyLineHeightPx = blockNaturalH * item.lineHeightMultiplier,
                )
                val gapPx = blockLineH.roundToInt().coerceAtLeast(1)
                measured += MeasuredItem.MeasuredText(item, layout, gapPx)
                val count = layout.lineCount
                if (count > 0) {
                    val blockTopY = cursorY
                    for (line in 0 until count) {
                        val topY = blockTopY + layout.getLineTop(line).roundToInt()
                        val lineBottomY = blockTopY + layout.getLineBottom(line).roundToInt()
                        val inkBottomY = blockTopY + layout.getLineBaseline(line).roundToInt() + inkDescent
                        atoms += LineAtom(
                            measuredIndex = idx,
                            lineIndex = line,
                            topY = topY,
                            bottomY = maxOf(lineBottomY, inkBottomY),
                            isLastOfItem = line == count - 1,
                        )
                    }
                    cursorY = blockTopY + layout.getLineBottom(count - 1).roundToInt() + gapPx
                }
            }

            is ReaderItem.HorizontalRule -> {
                val gapPx = blockGapPx(item, fallbackBodyLineH)
                measured += MeasuredItem.MeasuredAtomic(item, hrHeight, gapPx)
                atoms += LineAtom(idx, -1, cursorY, cursorY + hrHeight, isLastOfItem = true)
                cursorY += hrHeight + gapPx
            }

            is ReaderItem.ImageBlock -> {
                val gapPx = blockGapPx(item, fallbackBodyLineH)
                val box = readerImageBox(item.image, contentWidthPx, contentHeightPx)
                if (box.clamped) imageClamped = true
                val aspectH = box.heightPx
                measured += MeasuredItem.MeasuredAtomic(item, aspectH, gapPx)
                atoms += LineAtom(idx, -1, cursorY, cursorY + aspectH, isLastOfItem = true)
                cursorY += aspectH + gapPx
            }
        }
    }

    if (atoms.isEmpty()) return emptyList()
    val lineTops = IntArray(atoms.size) { atoms[it].topY }
    val lineBottoms = IntArray(atoms.size) { atoms[it].bottomY }
    return paginateMeasuredLayout(
        MeasuredChapterLayout(items, measured, atoms, lineTops, lineBottoms, imageClamped),
        contentHeightPx,
    )
}

internal data class HandleAnchor(
    val role: DragRole,
    val pos: Offset,
    val layer: HighlightAnchorLayer,
)

/**
 * Computes handle positions (in slice-local coordinates, centered on the line baseline) for [slice].
 * Single source of truth shared by painting in [ReaderSliceView] and cross-page/auto-scroll hit-testing
 * in [PagedReader] / [ScrollingReader].
 */
internal fun sliceHandlePositions(
    slice: PageSlice.TextSlice,
    activeSelection: ReaderSelection?,
    contentWidthPx: Float,
    handleRadiusPx: Float,
): List<HandleAnchor> {
    val sel = activeSelection ?: return emptyList()
    val item = slice.item
    if (item.text.isEmpty() || item.paragraphIndex < 0) return emptyList()
    val layout = slice.measured.layout
    val out = ArrayList<HandleAnchor>(2)
    val maxX = (contentWidthPx - handleRadiusPx).coerceAtLeast(handleRadiusPx)

    val firstSeg = sel.segments.firstOrNull()
    val firstRange = firstSeg?.let { selectionSegmentDisplayRange(it, item) }
    if (firstRange != null) {
        val dispIdx = firstRange.first.coerceIn(0, item.text.length - 1)
        if (dispIdx in slice.displayCharStart until slice.displayCharEnd) {
            val line = layout.getLineForOffset(dispIdx).coerceIn(slice.startLine, slice.endLine)
            val x = layout.getHorizontalPosition(dispIdx).coerceIn(handleRadiusPx, maxX)
            val y = layout.getLineBaseline(line) - slice.topPx
            out += HandleAnchor(DragRole.Start, Offset(x, y), item.layer)
        }
    }

    val lastSeg = sel.segments.lastOrNull()
    val lastRange = lastSeg?.let { selectionSegmentDisplayRange(it, item) }
    if (lastRange != null) {
        val endLocal = lastRange.last + 1
        val dispIdx = (endLocal - 1).coerceIn(0, item.text.length - 1)
        if (dispIdx in slice.displayCharStart until slice.displayCharEnd) {
            val line = layout.getLineForOffset(dispIdx).coerceIn(slice.startLine, slice.endLine)
            val rawX = if (endLocal >= layout.getLineEnd(line)) {
                layout.getLineRight(line)
            } else {
                layout.getHorizontalPosition(endLocal)
            }
            val x = rawX.coerceIn(handleRadiusPx, maxX)
            val y = layout.getLineBaseline(line) - slice.topPx
            out += HandleAnchor(DragRole.End, Offset(x, y), item.layer)
        }
    }
    return out
}

internal data class ResolvedDisplayHighlight(
    val span: HighlightSpan,
    val start: Int,
    val end: Int,
)

/**
 * Resolves [span] into local display char range `[start, end)` inside [item],
 * matching Android `BodySelectionIndex.searchRanges` and `BodySelectionIndex.savedRange`.
 */
internal fun resolveHighlightDisplayRange(
    item: ReaderItem.TextBlock,
    span: HighlightSpan,
    currentProfile: String,
): IntRange? {
    if (!item.selectable || item.isNoteSurface || item.paragraphIndex < 0) return null
    if (span.paragraphIndex != item.paragraphIndex) return null
    if (span.searchResult) {
        if (item.layer != HighlightAnchorLayer.ORIGINAL) return null
        val start = maxOf(0, span.startOffset - item.paragraphOffset)
        val end = minOf(item.text.length, span.endOffset - item.paragraphOffset)
        return if (start < end) start until end else null
    }
    if (span.layer != item.layer) return null
    val translated = span.layer == HighlightAnchorLayer.TRANSLATION
    val itemKey = item.translationKey.orEmpty()
    if (translated) {
        if (span.translationKey.isNotEmpty() &&
            span.translationKey.substringAfter(':') != itemKey.substringAfter(':')
        ) return null
    } else {
        if (span.translationKey.isNotEmpty() &&
            contentKeyParagraphStart(span.translationKey) != item.paragraphOffset
        ) return null
    }
    val quote = if (translated) span.translationQuote else span.quote
    if (quote != null) {
        val rawOffset = if (translated) {
            span.translationStartOffset ?: return null
        } else {
            span.startOffset - item.paragraphOffset
        }
        val expected = if (translated && span.translationProfile != currentProfile) -1 else rawOffset
        val at = locateExcerpt(item.text, quote, expected, span.beforeText, span.afterText) ?: return null
        return at until (at + quote.length)
    }
    val start = item.toDisplayOffset(span.startOffset)
    val end = item.toDisplayOffset(span.endOffset)
    return if (end > start) start until end else null
}

/** Matches Android's `ReaderMarks.highlightIdAt`: prefers shortest highlight, or cycles on repeat tap. */
internal fun nextHighlightAt(
    resolvedHighlights: List<ResolvedDisplayHighlight>,
    displayOffset: Int,
    currentlySelectedId: Long? = null,
): Long? {
    val hits = resolvedHighlights
        .filter { !it.span.searchResult && it.span.id > 0L && displayOffset in it.start until it.end }
        .sortedBy { it.end - it.start }
        .map { it.span.id }
        .distinct()
    if (currentlySelectedId == null) return hits.firstOrNull()
    val index = hits.indexOf(currentlySelectedId)
    if (index < 0 || hits.size < 2) return null
    return hits[(index + 1) % hits.size]
}

private fun chunkStartOfBlock(block: ReaderItem.TextBlock): Int =
    block.translationKey?.let(::contentKeyParagraphStart) ?: block.paragraphOffset

/**
 * Block lookup matching Android `BodySelectionIndex` `byId[Id(paragraph, chunkStart, layer)]` used by `wordsIn`:
 * keyed by `(paragraphIndex, layer, chunkStart)` rather than full `translationKey` string equality.
 */
private fun findSegmentBlock(seg: SelectionSegment, items: List<ReaderItem>): ReaderItem.TextBlock? {
    val segChunk = contentKeyParagraphStart(seg.translationKey)
    for (item in items) {
        if (item !is ReaderItem.TextBlock || !item.selectable || item.isNoteSurface || item.paragraphIndex < 0) continue
        if (item.paragraphIndex != seg.paragraphIndex || item.layer != seg.layer) continue
        if (chunkStartOfBlock(item) == segChunk) return item
    }
    return null
}

/**
 * Active lookup layer: use the explicitly recorded [touchLayer] from long-press / highlight tap when the
 * current selection still contains segments on that layer; otherwise fall back to the first segment's layer
 * (matching Android `layerAtTouch` fallback when the initial touch offset no longer lies in any segment).
 * Never infer layer from `touchWord` text, which can also occur on the other layer.
 */
private fun resolveSelectionTouchLayer(
    selection: ReaderSelection,
    touchLayer: HighlightAnchorLayer?,
): HighlightAnchorLayer {
    val fallback = selection.segments.firstOrNull()?.layer ?: HighlightAnchorLayer.ORIGINAL
    if (touchLayer != null && selection.segments.any { it.layer == touchLayer }) return touchLayer
    return fallback
}

/**
 * Saved highlight -> lookup aligned with Android `currentSelectionLookup` saved branch:
 * candidates are extracted from each span's CURRENT `resolveHighlightDisplayRange` interval on its
 * display block using that block's `languageTag` (the exact same block+range used for painting),
 * while `text` aggregates saved quotes and `layer` is the first span's layer.
 */
internal fun buildSavedHighlightsLookup(
    spans: List<HighlightSpan>,
    items: List<ReaderItem>,
    currentProfile: String,
    touchWord: String? = null,
): SelectionLookup? {
    val saved = spans.filter { !it.searchResult }
    if (saved.isEmpty()) return null
    val candidates = LinkedHashSet<String>()
    for (span in saved) {
        val remaining = ReaderWordResolver.MAX_CANDIDATES - candidates.size
        if (remaining <= 0) break
        val resolved = items.firstNotNullOfOrNull { item ->
            if (item !is ReaderItem.TextBlock) return@firstNotNullOfOrNull null
            val range = resolveHighlightDisplayRange(item, span, currentProfile)
            if (range != null && !range.isEmpty()) Triple(item, range.first, range.last + 1) else null
        } ?: continue
        ReaderWordResolver.wordsIn(resolved.first.text, resolved.second, resolved.third, remaining, resolved.first.languageTag)
            .forEach { candidates += it }
    }
    val text = saved.mapNotNull { it.quote?.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n")
    if (text.isEmpty()) return null
    val list = candidates.take(ReaderWordResolver.MAX_CANDIDATES)
    val defaultWord = touchWord?.takeIf { w -> list.any { it.equals(w, ignoreCase = true) } }
        ?: list.firstOrNull()
        ?: text
    return SelectionLookup(
        text = text,
        word = defaultWord,
        candidates = list,
        paragraphIndex = saved.minOfOrNull { it.paragraphIndex } ?: 0,
        layer = saved.first().layer,
    )
}

/**
 * Active selection -> lookup aligned with Android `currentSelectionLookup` active branch:
 * candidates are extracted per-segment ONLY from [touchLayer] segments (or the first segment's layer
 * when the touch layer is unknown or no longer selected), using each block's own `languageTag` and local range.
 */
internal fun buildSelectionLookup(
    selection: ReaderSelection,
    items: List<ReaderItem>,
    touchLayer: HighlightAnchorLayer? = null,
    touchWord: String? = null,
): SelectionLookup? {
    val text = selection.quote.trim()
    if (text.isEmpty() || selection.segments.isEmpty()) return null
    val layer = resolveSelectionTouchLayer(selection, touchLayer)
    val candidates = LinkedHashSet<String>()
    for (seg in selection.segments) {
        if (seg.layer != layer) continue
        val remaining = ReaderWordResolver.MAX_CANDIDATES - candidates.size
        if (remaining <= 0) break
        val block = findSegmentBlock(seg, items) ?: continue
        val base = if (seg.layer == HighlightAnchorLayer.TRANSLATION) 0 else block.paragraphOffset
        val from = (seg.startOffset - base).coerceIn(0, block.text.length)
        val to = (seg.endOffset - base).coerceIn(from, block.text.length)
        if (from >= to) continue
        ReaderWordResolver.wordsIn(block.text, from, to, remaining, block.languageTag)
            .forEach { candidates += it }
    }
    val list = candidates.take(ReaderWordResolver.MAX_CANDIDATES)
    val defaultWord = touchWord?.takeIf { w -> list.any { it.equals(w, ignoreCase = true) } }
        ?: list.firstOrNull()
        ?: text
    return SelectionLookup(
        text = text,
        word = defaultWord,
        candidates = list,
        paragraphIndex = selection.startParagraph,
        layer = layer,
    )
}

internal const val MARK_BASELINE_SHIFT = 0.55f
internal val MARK_INK_DAY = Color.Black
internal val MARK_WINE_DAY = Color(0xFF7A1734)

/**
 * Checks whether [selection] overlaps any saved (non-search) highlight in [highlights].
 * When [items] is provided, validates each highlight via [resolveHighlightDisplayRange]
 * (matching Android `selectionOverlapsSaved` against resolved `highlightMarks`).
 */
internal fun selectionOverlapsSaved(
    selection: ReaderSelection,
    highlights: List<HighlightSpan>,
    items: List<ReaderItem> = emptyList(),
    currentProfile: String = "",
): Boolean {
    if (highlights.isEmpty()) return false
    if (items.isNotEmpty()) {
        return selection.segments.any { seg ->
            val block = items.firstOrNull {
                it is ReaderItem.TextBlock && selectionSegmentDisplayRange(seg, it) != null
            } as? ReaderItem.TextBlock ?: return@any false
            val segRange = selectionSegmentDisplayRange(seg, block) ?: return@any false
            val segStart = segRange.first
            val segEnd = segRange.last + 1
            highlights.any { span ->
                if (span.searchResult || span.id <= 0L) return@any false
                val r = resolveHighlightDisplayRange(block, span, currentProfile) ?: return@any false
                segStart < (r.last + 1) && r.first < segEnd
            }
        }
    }
    return selection.segments.any { seg ->
        highlights.any { span ->
            !span.searchResult &&
                span.id > 0L &&
                span.paragraphIndex == seg.paragraphIndex &&
                span.layer == seg.layer &&
                seg.startOffset < span.endOffset &&
                span.startOffset < seg.endOffset
        }
    }
}

/**
 * Computes the bounding [Rect] in slice-local coordinates for a local display range `[dispStart, dispEnd)`
 * inside [slice], returning null if the range doesn't intersect [slice].
 */
internal fun sliceDisplayRangeBounds(
    slice: PageSlice.TextSlice,
    dispStart: Int,
    dispEnd: Int,
): Rect? {
    val layout = slice.measured.layout
    val textLen = layout.textLength
    if (textLen == 0) return null
    val s = dispStart.coerceIn(0, textLen)
    val e = dispEnd.coerceIn(s, textLen)
    if (e <= s) return null
    val line0 = layout.getLineForOffset(s).coerceAtLeast(slice.startLine)
    val line1 = layout.getLineForOffset((e - 1).coerceAtLeast(s)).coerceAtMost(slice.endLine)
    if (line1 < line0) return null
    var minL = Float.MAX_VALUE
    var maxR = 0f
    var minT = Float.MAX_VALUE
    var maxB = 0f
    for (line in line0..line1) {
        val ls = layout.getLineStart(line)
        val le = layout.getLineEnd(line)
        val segS = maxOf(s, ls)
        val segE = minOf(e, le)
        if (segE <= segS) continue
        val l = if (segS == ls) layout.getLineLeft(line) else layout.getHorizontalPosition(segS)
        val r = if (segE >= le) layout.getLineRight(line) else layout.getHorizontalPosition(segE)
        if (r <= l) continue
        minL = minOf(minL, l)
        maxR = maxOf(maxR, r)
        minT = minOf(minT, layout.getLineTop(line) - slice.topPx)
        maxB = maxOf(maxB, layout.getLineBottom(line) - slice.topPx)
    }
    return if (minL < maxR && minT < maxB) Rect(minL, minT, maxR, maxB) else null
}

/**
 * Computes the bounding [Rect] in slice-local coordinates for a paragraph-global range `[startOffset, endOffset)`
 * inside [slice], returning null if the range doesn't intersect [slice].
 */
internal fun sliceRangeBounds(
    slice: PageSlice.TextSlice,
    startOffset: Int,
    endOffset: Int,
): Rect? {
    val item = slice.item
    return sliceDisplayRangeBounds(slice, item.toDisplayOffset(startOffset), item.toDisplayOffset(endOffset))
}

/**
 * Menu placement and touch bounds ported 1:1 from Android `SelectionActionMenu.place`:
 * - `bounds` is placed at `topLeft` with `widthPx × heightPx`.
 * - `touchTopPx` is the top edge of Android `touchBounds` (expanded up to 16dp upward only when above anchor).
 */
internal data class SelectionToolbarPlacement(
    val topLeft: Offset,
    val widthPx: Float,
    val heightPx: Float,
    val touchTopPx: Float,
) {
    val touchHeightPx: Float get() = (topLeft.y + heightPx) - touchTopPx
}

/**
 * Candidate resolved range on a visible slice group, reduced to pure floats/ints so the Android
 * anchor filtering and end-line clipping rule can be unit-tested on the JVM.
 */
internal data class MenuAnchorCandidate(
    val itemOrder: Int,
    val from: Int,
    val to: Int,
    val visibleFrom: Int,
    val visibleTo: Int,
    val lineTopScreen: Float,
    val lineBottomScreen: Float,
    val endXScreen: Float,
    val topLineTopScreen: Float = lineTopScreen,
)

/** Pure core of Android `selectionMenuAnchor`: pick max end among visible ranges; hide if end line is clipped. */
internal fun computeSelectionMenuAnchor(
    candidates: List<MenuAnchorCandidate>,
    viewport: Rect,
): Rect? {
    if (viewport.width <= 0f || viewport.height <= 0f) return null
    val visible = candidates
        .filter { it.from >= 0 && it.from < it.to && it.to > it.visibleFrom && it.from < it.visibleTo }
    val best = visible
        .maxWithOrNull(compareBy<MenuAnchorCandidate> { it.itemOrder }.thenBy { it.to }) ?: return null
    if (best.lineTopScreen < viewport.top || best.lineBottomScreen > viewport.bottom) return null
    val selectionTop = visible.minOf { it.topLineTopScreen }.coerceAtLeast(viewport.top)
    return Rect(best.endXScreen, selectionTop, best.endXScreen, best.lineBottomScreen)
}

/**
 * Builds [MenuAnchorCandidate]s from on-screen slices (in reading order) and applies Android's exact
 * `selectionMenuAnchor` rule against [viewport] (`contentRect` bounds).
 * Each entry is `(slice, sliceScreenTopY)` in reading order where `sliceScreenTopY` is the screen Y of slice's canvas top.
 */
internal fun resolveSelectionMenuAnchor(
    visibleSlicesInOrder: List<Pair<PageSlice.TextSlice, Float>>,
    savedMode: Boolean,
    selectedHighlights: List<HighlightSpan>,
    selection: ReaderSelection?,
    translationProfile: String,
    viewport: Rect,
): Rect? {
    if (viewport.width <= 0f || viewport.height <= 0f || visibleSlicesInOrder.isEmpty()) return null

    // Group slices belonging to the same item in first-appearance (reading) order so one paragraph
    // split across multiple page slices contributes each range once and uses block-local offsets.
    val groups = LinkedHashMap<String, MutableList<Pair<PageSlice.TextSlice, Float>>>()
    visibleSlicesInOrder.forEach { entry ->
        val key = entry.first.item.key
        groups.getOrPut(key) { ArrayList() }.add(entry)
    }

    val candidates = ArrayList<MenuAnchorCandidate>()
    var groupOrder = 0
    groups.values.forEach { group ->
        val item = group.first().first.item
        if (item.selectable && !item.isNoteSurface) {
            val layout = group.first().first.measured.layout
            val visFrom = group.minOf { it.first.displayCharStart }
            val visTo = group.maxOf { it.first.displayCharEnd }
            val displayRanges: List<Pair<Int, Int>> = if (savedMode) {
                selectedHighlights.mapNotNull { span ->
                    if (span.searchResult) null else resolveHighlightDisplayRange(item, span, translationProfile)
                        ?.takeIf { r -> !r.isEmpty() }
                        ?.let { r -> r.first to (r.last + 1) }
                }.distinct()
            } else if (selection != null) {
                selection.segments.mapNotNull { seg ->
                    selectionSegmentDisplayRange(seg, item)
                        ?.let { r -> r.first to (r.last + 1) }
                }.distinct()
            } else {
                emptyList()
            }
            displayRanges.forEach { (from, to) ->
                if (from >= 0 && from < to && to <= layout.textLength) {
                    val startLocal = from.coerceIn(0, (layout.textLength - 1).coerceAtLeast(0))
                    val startLine = maxOf(
                        layout.getLineForOffset(startLocal),
                        group.minOf { it.first.startLine },
                    )
                    val startEntry = group.firstOrNull { startLine in it.first.startLine..it.first.endLine } ?: group.first()
                    val topLineTop = startEntry.second + layout.getLineTop(startLine) - startEntry.first.topPx

                    val endLocal = to.coerceIn(0, layout.textLength)
                    val line = layout.getLineForOffset((endLocal - 1).coerceIn(0, (layout.textLength - 1).coerceAtLeast(0)))
                    val entry = group.firstOrNull { line in it.first.startLine..it.first.endLine } ?: group.last()
                    val slice = entry.first
                    val sliceTopY = entry.second
                    val lineTop = sliceTopY + layout.getLineTop(line) - slice.topPx
                    val lineBottom = sliceTopY + layout.getLineBottom(line) - slice.topPx
                    val rawEndX = if (endLocal >= layout.getLineEnd(line)) {
                        layout.getLineRight(line)
                    } else {
                        layout.getHorizontalPosition(endLocal)
                    }
                    candidates += MenuAnchorCandidate(
                        itemOrder = groupOrder,
                        from = from,
                        to = to,
                        visibleFrom = visFrom,
                        visibleTo = visTo,
                        lineTopScreen = lineTop,
                        lineBottomScreen = lineBottom,
                        endXScreen = viewport.left + rawEndX,
                        topLineTopScreen = topLineTop,
                    )
                }
            }
        }
        groupOrder++
    }
    return computeSelectionMenuAnchor(candidates, viewport)
}

/**
 * Places the floating selection toolbar 1:1 with Android `SelectionActionMenu.place(anchor, viewport, actions)`.
 * [topBoundPx] and [bottomBoundPx] are the top/bottom content insets (`contentRect.top` and bottom inset from screen bottom).
 */
internal fun placeSelectionToolbar(
    anchor: Rect,
    actionCount: Int,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    marginPx: Float,
    topBoundPx: Float,
    bottomBoundPx: Float,
    density: Float,
): SelectionToolbarPlacement? {
    if (actionCount <= 0) return null
    val vpLeft = marginPx
    val vpTop = topBoundPx
    val vpRight = (viewportWidthPx - marginPx).coerceAtLeast(vpLeft)
    val vpBottom = (viewportHeightPx - bottomBoundPx).coerceAtLeast(vpTop)
    val vpW = (vpRight - vpLeft).coerceAtLeast(0f)
    val vpH = (vpBottom - vpTop).coerceAtLeast(0f)
    if (vpW <= 0f || vpH <= 0f) return null

    val menuW = minOf(SELECTION_MENU_CELL_DP * density * actionCount, vpW)
    val menuH = minOf(SELECTION_MENU_HEIGHT_DP * density, vpH)
    val gap = SELECTION_MENU_GAP_DP * density
    val left = (anchor.center.x - menuW / 2f).coerceIn(vpLeft, (vpRight - menuW).coerceAtLeast(vpLeft))
    // 放在整个可见选区上方并留出 gap 间距，避免与选区文字及手柄热区重叠；上方空间不足时回退到选区下方。
    val aboveTop = anchor.top - gap - menuH
    val preferred = if (aboveTop >= vpTop) aboveTop else anchor.bottom + gap
    val top = preferred.coerceIn(vpTop, (vpBottom - menuH).coerceAtLeast(vpTop))
    val touchTop = if (top < anchor.top) maxOf(vpTop, top - 16f * density) else top
    return SelectionToolbarPlacement(
        topLeft = Offset(left, top),
        widthPx = menuW,
        heightPx = menuH,
        touchTopPx = touchTop,
    )
}

/**
 * Draw-time base text color matching `buildChapterItems`'s color rules:
 * bilingual translations follow `translationColor`, body/original & REPLACE translations follow
 * `settings.bodyTextColor`, headings follow black on light surfaces or body color on dark surfaces,
 * and audio blocks keep their fixed accent color.
 */
/**
 * Renders a single [PageSlice] matching Android's exact highlight / selection visual language:
 * - Saved highlights: crisp baseline underlines (`#000000` 1.2dp normal, `#7A1734` 1.4dp with note,
 *   2.0dp when selected) with NO background block.
 * - New non-overlapping selection: crisp `#000000` 2.0dp baseline underline + 1.5dp start/end ticks,
 *   NO background block.
 * - Search hits & overlapping selection: soft wine overlay (`0x33801F2D`) behind text.
 * - Selection handles: white-halo (`9dp`) + black-dot (`4.5dp`) centered on line baseline (no vertical bar).
 * - Floating toolbar is rendered in the parent reader Overlay Box (0px layout shift).
 */
@Composable
internal fun ReaderSliceView(
    slice: PageSlice,
    chapter: Chapter,
    settings: ReaderSettings,
    translationProfile: String,
    translationColor: TranslationTextColor = TranslationTextColor.GRAY,
    highlights: List<HighlightSpan>,
    activeSelection: ReaderSelection?,
    onTap: () -> Unit,
    onTapEdge: ((tapXFraction: Float) -> Unit)? = null,
    outerViewportWidthPx: Float = 0f,
    horizontalMarginPx: Float = 0f,
    onClearSelection: () -> Unit = onTap,
    onSelect: (selection: ReaderSelection, touchWord: String?, touchLayer: HighlightAnchorLayer) -> Unit,
    onHighlightTapped: (id: Long, touchWord: String?, touchLayer: HighlightAnchorLayer) -> Unit,
    onHighlightLongPressed: (id: Long, touchWord: String?, touchLayer: HighlightAnchorLayer) -> Unit = { _, _, _ -> },
    onLinkTapped: (target: String, kind: LinkKind) -> Unit,
) {
    val density = LocalDensity.current
    val bodyColor = settings.bodyTextColor.color()
    val mutedColor = bodyColor.copy(alpha = 0.62f)
    val latestSelection by rememberUpdatedState(activeSelection)
    val latestHighlights by rememberUpdatedState(highlights)
    val latestChapter by rememberUpdatedState(chapter)
    val latestTranslationProfile by rememberUpdatedState(translationProfile)
    val latestOnTap by rememberUpdatedState(onTap)
    val latestOnTapEdge by rememberUpdatedState(onTapEdge)
    val latestOuterViewportWidthPx by rememberUpdatedState(outerViewportWidthPx)
    val latestHorizontalMarginPx by rememberUpdatedState(horizontalMarginPx)
    val latestOnClearSelection by rememberUpdatedState(onClearSelection)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val latestOnHighlightTapped by rememberUpdatedState(onHighlightTapped)
    val latestOnLinkTapped by rememberUpdatedState(onLinkTapped)

    when (slice) {
        is PageSlice.TextSlice -> {
            val item = slice.item
            val layout = slice.measured.layout
            val resolvedHighlights = remember(highlights, item.key, item.paragraphIndex, item.layer, item.text, translationProfile) {
                if (!item.selectable || item.isNoteSurface || item.paragraphIndex < 0) {
                    emptyList()
                } else {
                    highlights.mapNotNull { span ->
                        val range = resolveHighlightDisplayRange(item, span, translationProfile) ?: return@mapNotNull null
                        ResolvedDisplayHighlight(span, range.first, range.last + 1)
                    }
                }
            }
            // Per-block selection range resolved through the unified index semantics: matches both
            // layer and the block's own `translationKey` (so chunked translations only paint the
            // chunk they belong to) and converts ORIGINAL global offsets / TRANSLATION local offsets
            // to this block's display coordinates.
            val selectionSegment = if (!item.selectable || item.isNoteSurface || item.paragraphIndex < 0) {
                null
            } else {
                activeSelection?.segments?.firstOrNull { selectionSegmentDisplayRange(it, item) != null }
            }
            val selectionDisplayRange = selectionSegment?.let { selectionSegmentDisplayRange(it, item) }
            val selectionInSlice = selectionDisplayRange?.takeIf {
                item.toGlobalOffset(it.last + 1) > slice.charStart && item.toGlobalOffset(it.first) < slice.charEnd
            }
            val selectionOverlaps = remember(selectionInSlice, resolvedHighlights) {
                val range = selectionInSlice ?: return@remember false
                val segS = range.first
                val segE = range.last + 1
                resolvedHighlights.any { !it.span.searchResult && it.span.id > 0L && segS < it.end && it.start < segE }
            }

            // R20: ink stroke width is resolved purely at draw time — no syntheticStrokeRatio baked
            // into TextBlock and no relayout triggered by `settings.ink` changes.
            val strokePx = with(density) {
                if (item.isHeading) 0f else item.style.fontSize.toPx() * settings.ink.ratio
            }
            // R20: base text color resolved at draw time; pass Color.Unspecified when unchanged so
            // PositionedLinesBlockLayout / SkiaTextBlockLayout draw their cached layouts untouched.
            val targetBaseColor = readerDrawTimeBaseColor(item, bodyColor, translationColor.color())
            val drawBaseColor = if (targetBaseColor == item.style.color) Color.Unspecified else targetBaseColor

            Column(Modifier.fillMaxWidth()) {
                val sliceHeightDp = with(density) { slice.heightPx.toDp() }
                // Latest slice/highlights read inside a stable gesture coroutine: highlight DB Flow
                // updates (or activeHighlightId flips) must never restart detectTapGestures mid-long-press.
                val latestSlice by rememberUpdatedState(slice)
                val latestResolvedHighlights by rememberUpdatedState(resolvedHighlights)
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(sliceHeightDp)
                        .pointerInput(item.key, slice.startLine, slice.endLine) {
                            detectTapGestures(
                                onTap = { pos ->
                                    val curSlice = latestSlice
                                    val curItem = curSlice.item
                                    val curLayout = curSlice.measured.layout
                                    val curResolved = latestResolvedHighlights
                                    val fullPos = Offset(pos.x, pos.y + curSlice.topPx)
                                    val dispOff = offsetForCharacter(curLayout, fullPos, curItem.text.length, curSlice.startLine, curSlice.endLine)
                                    val curSel = latestSelection
                                    val selectedId = latestHighlights.firstOrNull { it.selected && !it.searchResult }?.id
                                    // Match Android onSingleTapUp: clear active selection / highlight first (or cycle overlapping highlights).
                                    if (curSel != null || selectedId != null) {
                                        if (curSel == null && selectedId != null) {
                                            val nextId = nextHighlightAt(curResolved, dispOff, selectedId)
                                            if (nextId != null) {
                                                val localOff = dispOff.coerceIn(0, (curItem.text.length - 1).coerceAtLeast(0))
                                                val word = ReaderWordResolver.wordAt(curItem.text, localOff, curItem.languageTag)
                                                    ?.let { curItem.text.substring(it.from, it.to) }
                                                latestOnHighlightTapped(nextId, word, curItem.layer)
                                                return@detectTapGestures
                                            }
                                        }
                                        latestOnClearSelection()
                                        return@detectTapGestures
                                    }
                                    val linkIdx = curItem.annotated.getStringAnnotations("link", dispOff, dispOff)
                                        .firstOrNull()?.item?.toIntOrNull()
                                    if (linkIdx != null) {
                                        curItem.links.getOrNull(linkIdx)?.let { latestOnLinkTapped(it.target, it.kind) }
                                        return@detectTapGestures
                                    }
                                    val hitId = nextHighlightAt(curResolved, dispOff, null)
                                    if (hitId != null) {
                                        val localOff = dispOff.coerceIn(0, (curItem.text.length - 1).coerceAtLeast(0))
                                        val word = ReaderWordResolver.wordAt(curItem.text, localOff, curItem.languageTag)
                                            ?.let { curItem.text.substring(it.from, it.to) }
                                        latestOnHighlightTapped(hitId, word, curItem.layer)
                                        return@detectTapGestures
                                    }
                                    val tapEdge = latestOnTapEdge
                                    if (tapEdge != null && size.width > 0) {
                                        val vpW = latestOuterViewportWidthPx
                                        val pageW = if (vpW > 0f) vpW else size.width.toFloat()
                                        val pageX = if (vpW > 0f) pos.x + latestHorizontalMarginPx else pos.x
                                        tapEdge((pageX / pageW).coerceIn(0f, 1f))
                                    } else {
                                        latestOnTap()
                                    }
                                },
                                onLongPress = { pos ->
                                    val curSlice = latestSlice
                                    val curItem = curSlice.item
                                    val curLayout = curSlice.measured.layout
                                    val curResolved = latestResolvedHighlights
                                    if (!curItem.selectable || curItem.paragraphIndex < 0 || curItem.text.isEmpty()) return@detectTapGestures
                                    val fullPos = Offset(pos.x, pos.y + curSlice.topPx)
                                    val dispOff = offsetForCharacter(curLayout, fullPos, curItem.text.length, curSlice.startLine, curSlice.endLine)
                                    val localOff = dispOff.coerceIn(0, curItem.text.length - 1)
                                    // Match Android selectWordAt: ALWAYS prioritize selecting the word under the finger
                                    // (even on top of an existing saved highlight, producing the wine overlap highlight state!).
                                    val wordSpan = ReaderWordResolver.wordAt(curItem.text, localOff, curItem.languageTag)
                                    if (wordSpan != null) {
                                        val quote = curItem.text.substring(wordSpan.from, wordSpan.to)
                                        if (quote.isNotBlank()) {
                                            val fullPara = if (curItem.layer == HighlightAnchorLayer.ORIGINAL) {
                                                latestChapter.paragraphs.getOrNull(curItem.paragraphIndex) ?: curItem.text
                                            } else {
                                                curItem.text
                                            }
                                            val globalStart = curItem.paragraphOffset + wordSpan.from
                                            val globalEnd = curItem.paragraphOffset + wordSpan.to
                                            val (before, after) = ReaderWordResolver.surroundingContext(fullPara, globalStart, globalEnd)
                                            ReaderSelection.of(
                                                listOf(
                                                    SelectionSegment(
                                                        paragraphIndex = curItem.paragraphIndex,
                                                        startOffset = globalStart,
                                                        endOffset = globalEnd,
                                                        quote = quote,
                                                        displayLength = fullPara.length,
                                                        layer = curItem.layer,
                                                        translationKey = curItem.translationKey.orEmpty(),
                                                        translationProfile = if (curItem.layer == HighlightAnchorLayer.TRANSLATION) latestTranslationProfile else "",
                                                        beforeText = before,
                                                        afterText = after,
                                                    ),
                                                ),
                                            )?.let { sel -> latestOnSelect(sel, quote, curItem.layer) }
                                            return@detectTapGestures
                                        }
                                    }
                                    // Android selectWordAt: non-word long-press on a saved highlight
                                    // directly switches to selecting that highlight.
                                    val hitId = nextHighlightAt(curResolved, dispOff, null)
                                    if (hitId != null) {
                                        val word = ReaderWordResolver.wordAt(curItem.text, localOff, curItem.languageTag)
                                            ?.let { curItem.text.substring(it.from, it.to) }
                                        latestOnHighlightTapped(hitId, word, curItem.layer)
                                    }
                                },
                            )
                        },
                ) {
                    val clipBottom = slice.bottomPx - slice.topPx
                    val markNormalW = 1.2.dp.toPx()
                    val markNoteW = 1.4.dp.toPx()
                    val markActiveW = 2.0.dp.toPx()
                    val tickW = 1.5.dp.toPx()
                    val padXSearch = 1.dp.toPx()
                    val padXOverlap = 2.dp.toPx()
                    val overlayColor = Color(
                        if (EinkDeviceRegistry.isEinkDevice) SELECTION_OVERLAY_EINK else SELECTION_OVERLAY_DAY,
                    )

                    clipRect(left = 0f, top = 0f, right = size.width, bottom = clipBottom) {
                        translate(top = -slice.topPx) {
                            // 1. Behind text: ONLY search hits and overlapping new selection get soft wine overlay.
                            resolvedHighlights.forEach { entry ->
                                if (entry.span.searchResult) {
                                    drawOverlayRuns(
                                        layout = layout,
                                        startOffset = entry.start,
                                        endOffset = entry.end,
                                        startLine = slice.startLine,
                                        endLine = slice.endLine,
                                        color = overlayColor,
                                        padX = padXSearch,
                                    )
                                }
                            }
                            if (selectionInSlice != null && selectionOverlaps) {
                                drawOverlayRuns(
                                    layout = layout,
                                    startOffset = selectionInSlice.first,
                                    endOffset = selectionInSlice.last + 1,
                                    startLine = slice.startLine,
                                    endLine = slice.endLine,
                                    color = overlayColor,
                                    padX = padXOverlap,
                                )
                            }

                            // 2. Render measured text (with hyphenated `-` & synthetic 5-level ink stroke)
                            layout.draw(this, slice.startLine, slice.endLine, strokePx, drawBaseColor)

                            // 3. Over text (matching Android drawMarks): pure baseline underlines, NO background block.
                            resolvedHighlights.forEach { entry ->
                                val span = entry.span
                                if (span.searchResult) return@forEach
                                val lineColor = if (span.hasNote) MARK_WINE_DAY else MARK_INK_DAY
                                val lineStroke = when {
                                    span.selected -> markActiveW
                                    span.hasNote -> markNoteW
                                    else -> markNormalW
                                }
                                drawBaselineMarkRuns(
                                    layout = layout,
                                    startOffset = entry.start,
                                    endOffset = entry.end,
                                    startLine = slice.startLine,
                                    endLine = slice.endLine,
                                    color = lineColor,
                                    strokePx = lineStroke,
                                    tickWidth = tickW,
                                    tickStart = false,
                                    tickEnd = false,
                                )
                            }
                            if (selectionInSlice != null && !selectionOverlaps && activeSelection != null) {
                                val firstSeg = activeSelection.segments.firstOrNull()
                                val lastSeg = activeSelection.segments.lastOrNull()
                                val isGlobalFirst = firstSeg != null &&
                                    selectionSegmentDisplayRange(firstSeg, item) != null
                                val isGlobalLast = lastSeg != null &&
                                    selectionSegmentDisplayRange(lastSeg, item) != null
                                drawBaselineMarkRuns(
                                    layout = layout,
                                    startOffset = selectionInSlice.first,
                                    endOffset = selectionInSlice.last + 1,
                                    startLine = slice.startLine,
                                    endLine = slice.endLine,
                                    color = MARK_INK_DAY,
                                    strokePx = markActiveW,
                                    tickWidth = tickW,
                                    tickStart = isGlobalFirst,
                                    tickEnd = isGlobalLast,
                                )
                            }
                        }
                    }
                }
                if (slice.gapAfterPx > 0) {
                    Spacer(Modifier.height(with(density) { slice.gapAfterPx.toDp() }))
                }
            }
        }

        is PageSlice.AtomicSlice -> {
            val hDp = with(density) { slice.heightPx.toDp() }
            val gapDp = with(density) { slice.gapAfterPx.toDp() }
            when (val item = slice.item) {
                is ReaderItem.HorizontalRule -> {
                    Box(
                        Modifier.fillMaxWidth().height(hDp),
                        contentAlignment = Alignment.Center,
                    ) {
                        HorizontalDivider(
                            modifier = Modifier.fillMaxWidth(0.36f),
                            thickness = 1.dp,
                            color = bodyColor.copy(alpha = 0.25f),
                        )
                    }
                }

                is ReaderItem.ImageBlock -> {
                    val imgPath = item.image?.path
                    val contentW = (outerViewportWidthPx - horizontalMarginPx * 2f).roundToInt().takeIf { it > 0 }
                        ?: with(density) { 360.dp.roundToPx() }
                    // Recover the clamped display width from the measured slice height so tall images
                    // keep their proportional width (Android imageBlockSize) instead of stretching.
                    val ratio = item.image?.let { img ->
                        if (img.width > 0 && img.height > 0) img.height.toFloat() / img.width.toFloat() else null
                    } ?: 0.75f
                    val boxWidthPx = (slice.heightPx / ratio).roundToInt().coerceIn(1, contentW)
                    val targetWidthPx = boxWidthPx
                    val bitmap by produceState(
                        initialValue = imgPath?.let { ReaderImageCache.peek(it, targetWidthPx) },
                        imgPath,
                        targetWidthPx,
                    ) {
                        value = imgPath?.let { ReaderImageCache.load(it, targetWidthPx) }
                    }
                    val boxWidthDp = with(density) { boxWidthPx.toDp() }
                    Box(
                        Modifier.fillMaxWidth().height(hDp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val loaded = bitmap
                        if (loaded != null) {
                            Image(
                                bitmap = loaded,
                                contentDescription = null,
                                contentScale = ContentScale.FillBounds,
                                modifier = Modifier.width(boxWidthDp).height(hDp),
                            )
                        } else {
                            Canvas(Modifier.width(boxWidthDp).height(hDp)) {
                                val r = CornerRadius(6f, 6f)
                                drawRoundRect(color = Color(0xFFEEEEEE), cornerRadius = r)
                                drawRoundRect(
                                    color = Color(0xFFD2D2D2),
                                    topLeft = Offset(1f, 1f),
                                    size = Size((size.width - 2f).coerceAtLeast(1f), (size.height - 2f).coerceAtLeast(1f)),
                                    cornerRadius = r,
                                    style = Stroke(width = 1f),
                                )
                            }
                        }
                    }
                }

                is ReaderItem.TextBlock -> Unit
            }
            if (slice.gapAfterPx > 0) {
                Spacer(Modifier.height(gapDp))
            }
        }
    }
}

private fun DrawScope.drawOverlayRuns(
    layout: ReaderBlockLayout,
    startOffset: Int,
    endOffset: Int,
    startLine: Int,
    endLine: Int,
    color: Color,
    padX: Float,
) {
    val textLen = layout.textLength
    if (textLen == 0) return
    val s = startOffset.coerceIn(0, textLen)
    val e = endOffset.coerceIn(s, textLen)
    if (e <= s) return
    val line0 = layout.getLineForOffset(s).coerceAtLeast(startLine)
    val line1 = layout.getLineForOffset((e - 1).coerceAtLeast(s)).coerceAtMost(endLine)
    if (line1 < line0) return
    for (line in line0..line1) {
        val top = layout.getLineTop(line)
        val bottom = layout.getLineBottom(line)
        for (range in layout.highlightHorizontalRanges(line, s, e)) {
            val l = (range.start - padX).coerceAtLeast(0f)
            val r = (range.endInclusive + padX).coerceAtMost(size.width)
            if (r <= l) continue
            drawRect(color = color, topLeft = Offset(l, top), size = Size(r - l, bottom - top))
        }
    }
}

private fun DrawScope.drawBaselineMarkRuns(
    layout: ReaderBlockLayout,
    startOffset: Int,
    endOffset: Int,
    startLine: Int,
    endLine: Int,
    color: Color,
    strokePx: Float,
    tickWidth: Float,
    tickStart: Boolean,
    tickEnd: Boolean,
) {
    val textLen = layout.textLength
    if (textLen == 0) return
    val s = startOffset.coerceIn(0, textLen)
    val e = endOffset.coerceIn(s, textLen)
    if (e <= s) return
    val globalLine0 = layout.getLineForOffset(s)
    val globalLine1 = layout.getLineForOffset((e - 1).coerceAtLeast(s))
    val firstLine = maxOf(globalLine0, startLine)
    val lastLine = minOf(globalLine1, endLine)
    if (lastLine < firstLine) return
    val descent = layout.lineDescent
    for (line in firstLine..lastLine) {
        val runs = layout.highlightHorizontalRanges(line, s, e)
        if (runs.isEmpty()) continue
        val baseline = layout.getLineBaseline(line)
        val y = baseline + descent * MARK_BASELINE_SHIFT
        val bottom = y + strokePx
        for (range in runs) {
            val l = range.start
            val r = range.endInclusive
            if (r <= l) continue
            drawRect(color = color, topLeft = Offset(l, y), size = Size(r - l, strokePx))
        }
        if (tickStart && line == globalLine0) {
            val l = runs.first().start
            drawRect(
                color = color,
                topLeft = Offset(l - tickWidth / 2f, baseline),
                size = Size(tickWidth, (bottom - baseline).coerceAtLeast(strokePx)),
            )
        }
        if (tickEnd && line == globalLine1) {
            val r = runs.last().endInclusive
            drawRect(
                color = color,
                topLeft = Offset(r - tickWidth / 2f, baseline),
                size = Size(tickWidth, (bottom - baseline).coerceAtLeast(strokePx)),
            )
        }
    }
}

/**
 * Resolves the character index directly under [fullPos] (matching Android's `offsetAtForWord`),
 * stepping back 1 char when touching the right half of a character so it doesn't spill onto a trailing space.
 */
private fun offsetForCharacter(
    layout: ReaderBlockLayout,
    fullPos: Offset,
    textLength: Int,
    startLine: Int,
    endLine: Int,
): Int {
    if (textLength <= 0) return 0
    val raw = layout.getOffsetForPosition(fullPos).coerceIn(0, textLength)
    val line = layout.getLineForOffset(raw.coerceAtMost(textLength - 1)).coerceIn(startLine, endLine)
    val lineStart = layout.getLineStart(line)
    val lineEnd = layout.getLineEnd(line)
    if (raw >= lineEnd && lineEnd > lineStart) return (lineEnd - 1).coerceIn(0, textLength - 1)
    if (raw > lineStart) {
        val xAtRaw = layout.getHorizontalPosition(raw)
        val isRtl = layout.isRtlAt(raw)
        if (if (isRtl) fullPos.x > xAtRaw else fullPos.x < xAtRaw) {
            return (raw - 1).coerceIn(0, textLength - 1)
        }
    }
    return raw.coerceIn(0, textLength - 1)
}

@Composable
internal fun SelectionHandlesOverlay(
    handles: List<HandleHitCandidate>,
    viewportTopPx: Float,
    viewportBottomPx: Float,
    handleRadiusPx: Float,
    handleHaloRadiusPx: Float,
    cullMarginPx: Float,
    modifier: Modifier = Modifier,
) {
    if (handles.isEmpty()) return
    Canvas(modifier = modifier.fillMaxSize()) {
        val visible = ArrayList<Offset>(handles.size)
        for (h in handles) {
            val clampedY = clampHandleYForViewport(h.center.y, viewportTopPx, viewportBottomPx, cullMarginPx)
                ?: continue
            visible += Offset(h.center.x, clampedY)
        }
        if (visible.isEmpty()) return@Canvas
        for (pos in visible) drawCircle(Color.White, handleHaloRadiusPx, pos)
        for (pos in visible) drawCircle(Color.Black, handleRadiusPx, pos)
    }
}
