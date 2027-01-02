package org.ao3reader.ui.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync
import org.ao3reader.core.model.LanguageDecision
import org.ao3reader.core.model.LanguageRoute
import org.ao3reader.core.model.LayoutLanguageRouter
import org.ao3reader.core.model.ReaderBodyFont
import org.ao3reader.core.model.ReaderSettings
import org.ao3reader.platform.LocalPlatformContext
import org.ao3reader.platform.PlatformFontKey
import org.ao3reader.platform.isIosPlatform
import org.ao3reader.platform.loadPlatformFontFamily
import org.ao3reader.platform.platformFontMetrics

internal enum class BodyFontScript {
    CHINESE,
    LATIN,
    SYSTEM,
}

internal fun bodyFontScript(decision: LanguageDecision): BodyFontScript {
    val tag = decision.normalizedTag?.let(LayoutLanguageRouter::normalizeTag)
    if (tag != null) {
        return when (tag.substringBefore('-').lowercase()) {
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

internal class ReaderFontSet private constructor(
    val chineseFont: ReaderBodyFont,
    val englishFont: ReaderBodyFont,
    private val families: Map<ReaderBodyFont, FontFamily>,
) {
    val key: String = "zh=${chineseFont.storageId};en=${englishFont.storageId}"
    private val naturalLineHeights = HashMap<Long, Float>()
    private val metricsLock = PlatformLock()

    fun resolveBodyFont(decision: LanguageDecision, kind: BlockKind): ReaderBodyFont {
        if (kind != BlockKind.Body) return ReaderBodyFont.SYSTEM
        return when (bodyFontScript(decision)) {
            BodyFontScript.CHINESE -> chineseFont
            BodyFontScript.LATIN -> englishFont
            BodyFontScript.SYSTEM -> ReaderBodyFont.SYSTEM
        }
    }

    fun fontFamilyFor(isChinese: Boolean): FontFamily {
        val target = if (isChinese) chineseFont else englishFont
        return fontFamily(target)
    }

    fun fontFamily(font: ReaderBodyFont): FontFamily =
        families[font] ?: when (font) {
            ReaderBodyFont.SOURCE_HAN_SANS -> FontFamily.SansSerif
            ReaderBodyFont.SYSTEM -> FontFamily.Serif
            else -> FontFamily.Serif
        }

    fun naturalLineHeight(font: ReaderBodyFont, fontPx: Float, context: PlatformContext?): Float {
        val cacheKey = (font.storageId.hashCode().toLong() shl 32) or (fontPx.toRawBits().toLong() and 0xFFFF_FFFFL)
        return metricsLock.withSync {
            naturalLineHeights.getOrPut(cacheKey) {
                platformFontMetrics(context, PlatformFontKey(font, fontPx, bold = false, italic = false)).naturalHeight
            }
        }
    }

    fun isSingleWeight(font: ReaderBodyFont): Boolean =
        font == ReaderBodyFont.SOURCE_HAN_SERIF || font == ReaderBodyFont.SOURCE_HAN_SANS

    fun isSingleWeightFamily(family: FontFamily?): Boolean {
        if (family == null) return false
        return (isSingleWeight(chineseFont) && families[chineseFont] === family) ||
            (isSingleWeight(englishFont) && families[englishFont] === family)
    }

    fun isAvailable(font: ReaderBodyFont): Boolean =
        font == ReaderBodyFont.SYSTEM || families.containsKey(font)

    companion object {
        val SYSTEM = ReaderFontSet(ReaderBodyFont.SYSTEM, ReaderBodyFont.SYSTEM, emptyMap())

        fun of(
            chineseFont: ReaderBodyFont,
            englishFont: ReaderBodyFont,
            families: Map<ReaderBodyFont, FontFamily>,
        ): ReaderFontSet = ReaderFontSet(chineseFont, englishFont, families)
    }
}

internal object ReaderFonts {
    private val singleWeightLock = PlatformLock()
    private val singleWeightFamilies = mutableSetOf<FontFamily>()

    fun registerSingleWeight(family: FontFamily) {
        singleWeightLock.withSync { singleWeightFamilies += family }
    }

    fun isSingleWeightFamily(family: FontFamily?): Boolean {
        if (!isIosPlatform || family == null) return false
        return singleWeightLock.withSync { family in singleWeightFamilies }
    }

    private val CHINESE_CANDIDATES = listOf(
        ReaderBodyFont.SOURCE_HAN_SERIF,
        ReaderBodyFont.SOURCE_HAN_SANS,
    )

    private val LATIN_CANDIDATES = listOf(
        ReaderBodyFont.CHARIS_SIL,
        ReaderBodyFont.YRSA,
    )

    fun candidatesFor(script: BodyFontScript): List<ReaderBodyFont> = when (script) {
        BodyFontScript.CHINESE -> CHINESE_CANDIDATES
        BodyFontScript.LATIN -> LATIN_CANDIDATES
        BodyFontScript.SYSTEM -> emptyList()
    }

    fun available(script: BodyFontScript): List<ReaderBodyFont> =
        listOf(ReaderBodyFont.SYSTEM) + candidatesFor(script)
}

@Composable
internal fun rememberReaderFonts(settings: ReaderSettings): ReaderFontSet {
    val context = LocalPlatformContext.current
    return produceState(ReaderFontSet.SYSTEM, context, settings.chineseFont, settings.englishFont) {
        value = withContext(Dispatchers.IO) {
            val map = linkedMapOf<ReaderBodyFont, FontFamily>()
            if (settings.chineseFont != ReaderBodyFont.SYSTEM) {
                val fam = loadPlatformFontFamily(context, settings.chineseFont)
                if (settings.chineseFont == ReaderBodyFont.SOURCE_HAN_SERIF ||
                    settings.chineseFont == ReaderBodyFont.SOURCE_HAN_SANS
                ) {
                    ReaderFonts.registerSingleWeight(fam)
                }
                map[settings.chineseFont] = fam
            }
            if (settings.englishFont != ReaderBodyFont.SYSTEM) {
                map[settings.englishFont] = loadPlatformFontFamily(context, settings.englishFont)
            }
            ReaderFontSet.of(settings.chineseFont, settings.englishFont, map)
        }
    }.value
}
