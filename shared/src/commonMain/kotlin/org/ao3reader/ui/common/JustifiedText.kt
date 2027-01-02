package org.ao3reader.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.rememberTextMeasurer
import org.ao3reader.core.model.LinkFormat
import org.ao3reader.core.model.ReaderBlockAlign
import org.ao3reader.core.model.ReaderBodyFont
import org.ao3reader.platform.LocalPlatformContext
import org.ao3reader.ui.reader.BlockKind
import org.ao3reader.ui.reader.PlannedEnglishBlockLayout
import org.ao3reader.ui.reader.PlannedMixedBlockLayout
import org.ao3reader.ui.reader.ReaderBlockLayout
import org.ao3reader.ui.reader.SkiaTextBlockLayout
import org.ao3reader.ui.reader.WordMeasureCache
import org.ao3reader.ui.reader.containsHan
import kotlin.math.ceil

private data class SummaryParagraphBlock(
    val text: String,
    val layout: ReaderBlockLayout,
    val topPx: Float,
    val visibleLines: Int,
    val links: List<LinkFormat>,
    val truncatedLine: Int,
    val ellipsisLayout: TextLayoutResult?,
    val ellipsisX: Float,
)

/**
 * Multi-language justified summary renderer matching Android's `SummaryTextLayout.kt`:
 * splits paragraphs on `\n`, chooses CJK mixed optical layout or English Knuth-Plass hyphenated
 * layout per paragraph, supports clickable inline links, and truncates cleanly at [maxLines] with `…`.
 */
@Composable
fun JustifiedText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    color: Color = MaterialTheme.colorScheme.onSurface,
    maxLines: Int = Int.MAX_VALUE,
    links: List<LinkFormat> = emptyList(),
    linkColor: Color = MaterialTheme.colorScheme.primary,
    onLinkClick: ((LinkFormat) -> Unit)? = null,
) {
    val platformContext = LocalPlatformContext.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 256)
    val surfaceColor = MaterialTheme.colorScheme.surface
    val resolvedStyle = remember(style, color) {
        style.copy(
            fontFamily = style.fontFamily ?: FontFamily.Serif,
            color = color,
            textAlign = TextAlign.Justify,
        )
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val widthPx = constraints.maxWidth.takeIf { it > 0 && it < Constraints.Infinity }
            ?: with(density) { maxWidth.roundToPx() }.coerceAtLeast(1)
        val fontScalePxPerSp = with(density) { 1.sp.toPx() }
        val fontSizePx = (resolvedStyle.fontSize.value.takeIf { it > 0f } ?: 14f) * fontScalePxPerSp
        val lineHeightPx = if (resolvedStyle.lineHeight.isSp) {
            resolvedStyle.lineHeight.value * fontScalePxPerSp
        } else {
            fontSizePx * 1.48f
        }
        val click = onLinkClick?.takeIf { links.isNotEmpty() }

        val (blocks, totalHeightPx) = remember(
            text,
            widthPx,
            resolvedStyle,
            maxLines,
            links,
            linkColor,
            surfaceColor,
            click != null,
        ) {
            val normalized = text.replace("\r\n", "\n")
            val rawParts = normalized.split('\n')
            val wordCache = WordMeasureCache(textMeasurer, platformContext)
            val ellipStyle = resolvedStyle.copy(textAlign = TextAlign.Start)
            val ellipLayout = wordCache.measure("…", ellipStyle)
            val ellipW = if (ellipLayout.lineCount > 0) ellipLayout.getLineRight(0) else fontSizePx * 0.6f

            data class BuiltPara(
                val text: String,
                val layout: ReaderBlockLayout,
                val blank: Boolean,
                val links: List<LinkFormat>,
            )

            val built = ArrayList<BuiltPara>(rawParts.size)
            var cursor = 0
            for (part in rawParts) {
                val partStart = cursor
                cursor += part.length + 1
                val blank = part.isBlank()
                val clippedLinks = if (blank || click == null) emptyList() else {
                    links.mapNotNull { l ->
                        val s = maxOf(l.start, partStart) - partStart
                        val e = minOf(l.end, partStart + part.length) - partStart
                        if (e > s) l.copy(start = s, end = e) else null
                    }
                }
                val layout: ReaderBlockLayout = if (blank) {
                    SkiaTextBlockLayout(
                        textMeasurer.measure(
                            text = " ",
                            style = resolvedStyle.copy(textAlign = TextAlign.Start),
                            constraints = Constraints.fixedWidth(widthPx),
                        ),
                    )
                } else {
                    val planned: ReaderBlockLayout? = runCatching {
                        if (containsHan(part)) {
                            PlannedMixedBlockLayout.buildOrNull(
                                text = part,
                                baseStyle = resolvedStyle,
                                bodyFont = ReaderBodyFont.SYSTEM,
                                blockKind = BlockKind.Body,
                                format = null,
                                links = clippedLinks,
                                linkColor = linkColor,
                                surfaceColor = surfaceColor,
                                contentWidthPx = widthPx.toFloat(),
                                firstLineIndentPx = 0f,
                                softBreakIndentPx = 0f,
                                fontSizePx = fontSizePx,
                                lineHeightPx = lineHeightPx,
                                cache = wordCache,
                                platformContext = platformContext,
                            )
                        } else {
                            PlannedEnglishBlockLayout.buildOrNull(
                                text = part,
                                baseStyle = resolvedStyle,
                                bodyFont = ReaderBodyFont.SYSTEM,
                                blockKind = BlockKind.Body,
                                alignment = ReaderBlockAlign.DEFAULT,
                                format = null,
                                links = clippedLinks,
                                linkColor = linkColor,
                                surfaceColor = surfaceColor,
                                contentWidthPx = widthPx.toFloat(),
                                firstLineIndentPx = 0f,
                                softBreakIndentPx = 0f,
                                fontSizePx = fontSizePx,
                                lineHeightPx = lineHeightPx,
                                cache = wordCache,
                                platformContext = platformContext,
                                hyphenLanguage = "en",
                                languageTag = "en",
                            )
                        }
                    }.getOrNull()
                    planned ?: SkiaTextBlockLayout(
                        textMeasurer.measure(
                            text = buildAnnotatedString {
                                append(part)
                                clippedLinks.forEach { l ->
                                    val s = l.start.coerceIn(0, part.length)
                                    val e = l.end.coerceIn(s, part.length)
                                    if (e > s) {
                                        addStyle(
                                            SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
                                            s,
                                            e,
                                        )
                                    }
                                }
                            },
                            style = resolvedStyle,
                            constraints = Constraints.fixedWidth(widthPx),
                        ),
                    )
                }
                built += BuiltPara(part, layout, blank, clippedLinks)
            }

            val totalLines = built.sumOf { it.layout.lineCount }
            val limit = if (maxLines <= 0) 0 else maxLines
            val isTruncated = limit < Int.MAX_VALUE && totalLines > limit

            val out = ArrayList<SummaryParagraphBlock>(built.size)
            var y = 0f
            var remaining = limit
            for (bp in built) {
                if (remaining <= 0) break
                val lc = bp.layout.lineCount
                if (lc <= 0) continue
                val take = minOf(lc, remaining)
                val truncLine = if (isTruncated && remaining <= lc) take - 1 else -1
                val blockBottom = bp.layout.getLineBottom(take - 1)
                val ellipX = if (truncLine >= 0) {
                    val lineR = bp.layout.getLineRight(truncLine)
                    minOf(lineR, (widthPx.toFloat() - ellipW).coerceAtLeast(0f))
                } else 0f
                out += SummaryParagraphBlock(
                    text = bp.text,
                    layout = bp.layout,
                    topPx = y,
                    visibleLines = take,
                    links = bp.links,
                    truncatedLine = truncLine,
                    ellipsisLayout = if (truncLine >= 0) ellipLayout else null,
                    ellipsisX = ellipX,
                )
                y += blockBottom
                remaining -= take
            }
            out to ceil(y).toInt().coerceAtLeast(1)
        }

        val heightDp = with(density) { totalHeightPx.toDp() }
        val tapModifier = if (click == null) {
            Modifier
        } else {
            Modifier.pointerInput(blocks, click) {
                detectTapGestures { pos ->
                    val target = blocks.firstOrNull { b ->
                        val bottom = b.topPx + b.layout.getLineBottom((b.visibleLines - 1).coerceAtLeast(0))
                        pos.y in b.topPx..bottom
                    } ?: return@detectTapGestures
                    if (target.links.isEmpty()) return@detectTapGestures
                    val localOff = target.layout.getOffsetForPosition(Offset(pos.x, pos.y - target.topPx))
                    target.links.firstOrNull { localOff in it.start until it.end }?.let(click)
                }
            }
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(heightDp)
                .then(tapModifier),
        ) {
            for (b in blocks) {
                if (b.visibleLines <= 0) continue
                val lastVisible = b.visibleLines - 1
                val blockBottom = b.layout.getLineBottom(lastVisible)
                translate(top = b.topPx) {
                    if (b.truncatedLine >= 0 && b.ellipsisLayout != null) {
                        if (b.truncatedLine > 0) {
                            clipRect(
                                left = 0f,
                                top = 0f,
                                right = size.width,
                                bottom = b.layout.getLineBottom(b.truncatedLine - 1),
                            ) {
                                b.layout.draw(this, 0, b.truncatedLine - 1, 0f)
                            }
                        }
                        val tTop = b.layout.getLineTop(b.truncatedLine)
                        val tBottom = b.layout.getLineBottom(b.truncatedLine)
                        clipRect(
                            left = 0f,
                            top = tTop,
                            right = b.ellipsisX.coerceAtLeast(0f),
                            bottom = tBottom,
                        ) {
                            b.layout.draw(this, b.truncatedLine, b.truncatedLine, 0f)
                        }
                        drawText(
                            textLayoutResult = b.ellipsisLayout,
                            topLeft = Offset(b.ellipsisX, tTop),
                        )
                    } else {
                        clipRect(left = 0f, top = 0f, right = size.width, bottom = blockBottom) {
                            b.layout.draw(this, 0, lastVisible, 0f)
                        }
                    }
                }
            }
        }
    }
}
