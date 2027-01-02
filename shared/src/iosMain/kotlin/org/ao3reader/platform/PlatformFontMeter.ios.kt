@file:OptIn(ExperimentalForeignApi::class)

package org.ao3reader.platform

import kotlinx.cinterop.ExperimentalForeignApi
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync
import org.ao3reader.core.model.ReaderBodyFont
import org.ao3reader.core.model.inkPadding
import org.jetbrains.skia.Data
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontEdging
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Point
import org.jetbrains.skia.Typeface
import org.jetbrains.skia.shaper.RunHandler
import org.jetbrains.skia.shaper.RunInfo
import org.jetbrains.skia.shaper.Shaper
import org.jetbrains.skia.shaper.ShapingOptions
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.dataWithContentsOfFile
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private val meterLock = PlatformLock()
private val typefaceCache = HashMap<Triple<ReaderBodyFont, Boolean, Boolean>, Typeface?>(16)
private val fontCache = LinkedHashMap<PlatformFontKey, Font>(32)
private const val MAX_CACHED_FONTS = 128

private val sharedShaper: Shaper? by lazy {
    runCatching { Shaper.makeShapeDontWrapOrReorder(FontMgr.default) }.getOrNull()
}

private fun bundledFontFileName(font: ReaderBodyFont, bold: Boolean, italic: Boolean): String? = when (font) {
    ReaderBodyFont.SOURCE_HAN_SERIF -> "source_han_serif_cn_regular.otf"
    ReaderBodyFont.SOURCE_HAN_SANS -> "source_han_sans_cn_regular.otf"
    ReaderBodyFont.CHARIS_SIL -> when {
        bold && italic -> "charissil_bolditalic.ttf"
        bold -> "charissil_bold.ttf"
        italic -> "charissil_italic.ttf"
        else -> "charissil_regular.ttf"
    }
    ReaderBodyFont.YRSA -> when {
        bold && italic -> "yrsa_bolditalic.ttf"
        bold -> "yrsa_bold.ttf"
        italic -> "yrsa_italic.ttf"
        else -> "yrsa_regular.ttf"
    }
    ReaderBodyFont.SYSTEM -> null
}

private fun isSingleWeightFont(font: ReaderBodyFont): Boolean =
    font == ReaderBodyFont.SOURCE_HAN_SERIF || font == ReaderBodyFont.SOURCE_HAN_SANS

private fun resolveTypeface(font: ReaderBodyFont, bold: Boolean, italic: Boolean): Typeface? {
    val cacheKey = Triple(font, bold, italic)
    if (typefaceCache.containsKey(cacheKey)) return typefaceCache[cacheKey]
    val skiaStyle = when {
        bold && italic -> FontStyle.BOLD_ITALIC
        bold -> FontStyle.BOLD
        italic -> FontStyle.ITALIC
        else -> FontStyle.NORMAL
    }
    val fileName = bundledFontFileName(font, bold, italic)
    val loaded = if (fileName != null) {
        val root = NSBundle.mainBundle.resourcePath
        val data = if (root != null) NSData.dataWithContentsOfFile("$root/$fileName") else null
        val bytes = data?.toByteArray()
        if (bytes != null && bytes.isNotEmpty()) {
            runCatching {
                FontMgr.default.makeFromData(Data.makeFromBytes(bytes, 0, bytes.size), 0)
            }.getOrNull()
        } else {
            null
        }
    } else {
        null
    }
    val resolved = loaded
        ?: if (font == ReaderBodyFont.SOURCE_HAN_SANS) {
            FontMgr.default.matchFamilyStyle(".AppleSystemUIFont", skiaStyle)
                ?: FontMgr.default.matchFamilyStyle("Helvetica Neue", skiaStyle)
                ?: FontMgr.default.matchFamilyStyle("Helvetica", skiaStyle)
                ?: FontMgr.default.matchFamilyStyle("PingFang SC", skiaStyle)
                ?: FontMgr.default.matchFamilyStyle("sans-serif", skiaStyle)
                ?: FontMgr.default.legacyMakeTypeface("sans-serif", skiaStyle)
        } else {
            FontMgr.default.matchFamilyStyle(".AppleSystemUIFontSerif", skiaStyle)
                ?: FontMgr.default.matchFamilyStyle("Times", skiaStyle)
                ?: FontMgr.default.matchFamilyStyle("Times New Roman", skiaStyle)
                ?: FontMgr.default.matchFamilyStyle("serif", skiaStyle)
                ?: FontMgr.default.legacyMakeTypeface("serif", skiaStyle)
        }
    typefaceCache[cacheKey] = resolved
    return resolved
}

private fun resolveSkiaFont(key: PlatformFontKey): Font {
    val lookupKey = if (key.languageTag == null) key else key.copy(languageTag = null)
    fontCache[lookupKey]?.let {
        fontCache.remove(lookupKey)
        fontCache[lookupKey] = it
        return it
    }
    val typeface = resolveTypeface(key.bodyFont, key.bold, key.italic)
    val singleWeight = isSingleWeightFont(key.bodyFont)
    val skewX = if (singleWeight && key.italic) -0.25f else 0f
    val font = Font(typeface, key.sizePx.coerceAtLeast(1f), 1f, skewX).apply {
        isSubpixel = true
        edging = FontEdging.ANTI_ALIAS
        if (singleWeight && key.bold) {
            isEmboldened = true
        }
    }
    if (fontCache.size >= MAX_CACHED_FONTS) {
        fontCache.remove(fontCache.keys.first())
    }
    fontCache[lookupKey] = font
    return font
}

private fun utf16ToUtf8Offset(s: String, utf16Index: Int): Int {
    val end = utf16Index.coerceIn(0, s.length)
    var bytes = 0
    var i = 0
    while (i < end) {
        val c = s[i]
        when {
            c.code < 0x80 -> {
                bytes += 1
                i += 1
            }
            c.code < 0x800 -> {
                bytes += 2
                i += 1
            }
            c.isHighSurrogate() && i + 1 < end && s[i + 1].isLowSurrogate() -> {
                bytes += 4
                i += 2
            }
            else -> {
                bytes += 3
                i += 1
            }
        }
    }
    return bytes
}

private fun utf8ByteCount(s: String): Int = utf16ToUtf8Offset(s, s.length)

internal actual fun platformFontMetrics(
    context: PlatformContext?,
    key: PlatformFontKey,
): PlatformFontMetrics = meterLock.withSync {
    val m = resolveSkiaFont(key).metrics
    val ascent = -abs(m.ascent)
    val descent = abs(m.descent)
    if (!ascent.isFinite() || !descent.isFinite() || descent <= ascent) {
        PlatformFontMetrics(-key.sizePx * 0.8f, key.sizePx * 0.2f)
    } else {
        PlatformFontMetrics(ascent, descent)
    }
}

internal actual fun platformSpaceWidth(
    context: PlatformContext?,
    key: PlatformFontKey,
): Float = meterLock.withSync {
    val w = runCatching { resolveSkiaFont(key).measureTextWidth(" ") }.getOrDefault(0f)
    if (w.isFinite() && w > 0f) w else key.sizePx * 0.25f
}

internal actual fun platformRunAdvance(
    context: PlatformContext?,
    key: PlatformFontKey,
    text: String,
    start: Int,
    end: Int,
    ctxStart: Int,
    ctxEnd: Int,
    offset: Int,
): Float {
    val s = start.coerceIn(0, text.length)
    val e = end.coerceIn(s, text.length)
    val o = offset.coerceIn(s, e)
    if (s >= e || o <= s) return 0f
    if (o - s == 1 && text[s] == ' ') return platformSpaceWidth(context, key)
    val cs = ctxStart.coerceIn(0, s)
    val ce = ctxEnd.coerceIn(e, text.length)

    return meterLock.withSync {
        val font = resolveSkiaFont(key)
        val shaper = sharedShaper
        if (shaper != null) {
            val ctxStr = text.substring(cs, ce)
            if (cs == s && ce == e && o == e) {
                var totalAdvance = 0f
                val handler = object : RunHandler {
                    override fun beginLine() {}
                    override fun runInfo(info: RunInfo?) {
                        if (info != null) totalAdvance += info.advanceX
                    }
                    override fun commitRunInfo() {}
                    override fun runOffset(info: RunInfo?): Point = Point.ZERO
                    override fun commitRun(
                        info: RunInfo?,
                        glyphs: ShortArray?,
                        positions: Array<Point?>?,
                        clusters: IntArray?,
                    ) {}
                    override fun commitLine() {}
                }
                runCatching {
                    shaper.shape(ctxStr, font, ShapingOptions.DEFAULT, Float.POSITIVE_INFINITY, handler)
                }
                if (totalAdvance.isFinite() && totalAdvance > 0f) return@withSync totalAdvance
            } else {
                val startUtf8 = utf16ToUtf8Offset(ctxStr, s - cs)
                val targetUtf8 = utf16ToUtf8Offset(ctxStr, o - cs)
                var runCursorX = 0f
                var startX: Float? = null
                var endX: Float? = null

                fun resolveXInRun(
                    target: Int,
                    runBegin: Int,
                    runEnd: Int,
                    runX: Float,
                    runAdv: Float,
                    positions: Array<Point?>?,
                    clusters: IntArray?,
                ): Float? {
                    if (target < runBegin || target > runEnd) return null
                    if (target == runBegin) return runX
                    if (target == runEnd) return runX + runAdv
                    if (positions == null || clusters == null || clusters.isEmpty()) {
                        val frac = (target - runBegin).toFloat() / (runEnd - runBegin).coerceAtLeast(1)
                        return runX + runAdv * frac
                    }
                    val count = min(positions.size, clusters.size)
                    var g = 0
                    while (g < count) {
                        val cStart = clusters[g]
                        var nextG = g + 1
                        while (nextG < count && clusters[nextG] == cStart) nextG++
                        val cEnd = if (nextG < count) clusters[nextG] else runEnd
                        val gX0 = runX + (positions[g]?.x ?: 0f)
                        val gX1 = if (nextG < count) runX + (positions[nextG]?.x ?: runAdv) else runX + runAdv
                        if (target in cStart until cEnd) {
                            val frac = (target - cStart).toFloat() / (cEnd - cStart).coerceAtLeast(1)
                            return gX0 + (gX1 - gX0) * frac
                        }
                        g = nextG
                    }
                    return runX + runAdv
                }

                val handler = object : RunHandler {
                    override fun beginLine() {}
                    override fun runInfo(info: RunInfo?) {}
                    override fun commitRunInfo() {}
                    override fun runOffset(info: RunInfo?): Point = Point.ZERO
                    override fun commitRun(
                        info: RunInfo?,
                        glyphs: ShortArray?,
                        positions: Array<Point?>?,
                        clusters: IntArray?,
                    ) {
                        if (info == null) return
                        val rBegin = info.rangeBegin
                        val rEnd = info.rangeEnd
                        val rAdv = info.advanceX
                        if (startX == null && startUtf8 in rBegin..rEnd) {
                            startX = resolveXInRun(startUtf8, rBegin, rEnd, runCursorX, rAdv, positions, clusters)
                        }
                        if (endX == null && targetUtf8 in rBegin..rEnd) {
                            endX = resolveXInRun(targetUtf8, rBegin, rEnd, runCursorX, rAdv, positions, clusters)
                        }
                        runCursorX += rAdv
                    }
                    override fun commitLine() {}
                }
                runCatching {
                    shaper.shape(ctxStr, font, ShapingOptions.DEFAULT, Float.POSITIVE_INFINITY, handler)
                }
                val x0 = startX
                val x1 = endX
                if (x0 != null && x1 != null) {
                    val adv = abs(x1 - x0)
                    if (adv.isFinite() && adv > 0f) return@withSync adv
                }
            }
        }
        val measured = runCatching { font.measureTextWidth(text.substring(s, o)) }.getOrDefault(0f)
        if (measured.isFinite() && measured > 0f) measured else (o - s) * key.sizePx * 0.5f
    }
}

internal actual fun platformTextBounds(
    context: PlatformContext?,
    key: PlatformFontKey,
    text: String,
    start: Int,
    end: Int,
): PlatformTextBounds {
    val s = start.coerceIn(0, text.length)
    val e = end.coerceIn(s, text.length)
    if (s >= e) return PlatformTextBounds(0f, 0f, 0f, 0f, isEmpty = true)
    val sub = text.substring(s, e)
    return meterLock.withSync {
        val font = resolveSkiaFont(key)
        val shaper = sharedShaper
        if (shaper != null) {
            var runOriginX = 0f
            var minL = Float.POSITIVE_INFINITY
            var minT = Float.POSITIVE_INFINITY
            var maxR = Float.NEGATIVE_INFINITY
            var maxB = Float.NEGATIVE_INFINITY
            var hasAny = false
            val handler = object : RunHandler {
                override fun beginLine() {}
                override fun runInfo(info: RunInfo?) {}
                override fun commitRunInfo() {}
                override fun runOffset(info: RunInfo?): Point = Point.ZERO
                override fun commitRun(
                    info: RunInfo?,
                    glyphs: ShortArray?,
                    positions: Array<Point?>?,
                    clusters: IntArray?,
                ) {
                    if (info == null) return
                    if (glyphs != null && glyphs.isNotEmpty() && positions != null) {
                        val runFont = info.font ?: font
                        val rects = runCatching { runFont.getBounds(glyphs) }.getOrNull()
                        if (rects != null) {
                            val count = minOf(glyphs.size, positions.size, rects.size)
                            for (i in 0 until count) {
                                val r = rects[i]
                                if (r.isEmpty) continue
                                val px = runOriginX + (positions[i]?.x ?: 0f)
                                val py = positions[i]?.y ?: 0f
                                minL = min(minL, r.left + px)
                                minT = min(minT, r.top + py)
                                maxR = max(maxR, r.right + px)
                                maxB = max(maxB, r.bottom + py)
                                hasAny = true
                            }
                        }
                    }
                    runOriginX += info.advanceX
                }
                override fun commitLine() {}
            }
            runCatching {
                shaper.shape(sub, font, ShapingOptions.DEFAULT, Float.POSITIVE_INFINITY, handler)
            }
            if (hasAny && minL.isFinite() && maxR.isFinite() && maxR > minL) {
                return@withSync PlatformTextBounds(minL, minT, maxR, maxB, isEmpty = false)
            }
        }
        val rect = runCatching { font.measureText(sub) }.getOrNull()
        if (rect == null || rect.isEmpty) {
            PlatformTextBounds(0f, 0f, 0f, 0f, isEmpty = true)
        } else {
            PlatformTextBounds(rect.left, rect.top, rect.right, rect.bottom, isEmpty = false)
        }
    }
}

internal actual fun platformHyphenMetrics(
    context: PlatformContext?,
    key: PlatformFontKey,
): PlatformHyphenMetrics {
    val advance = platformRunAdvance(context, key, "-", 0, 1).takeIf { it.isFinite() && it > 0f }
        ?: (key.sizePx * 0.30f)
    val bounds = platformTextBounds(context, key, "-", 0, 1)
    return PlatformHyphenMetrics(
        advance = advance,
        inkLeft = if (bounds.isEmpty) 0f else bounds.left,
        inkRight = if (bounds.isEmpty) advance else bounds.right,
        padding = inkPadding(key.sizePx),
    )
}
