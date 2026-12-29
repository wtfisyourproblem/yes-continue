package org.ao3reader.ui.reader

import android.content.res.Resources
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.ao3reader.R
import org.ao3reader.core.model.ReaderBodyFont
import org.ao3reader.core.model.ReaderSettings
import java.util.concurrent.ConcurrentHashMap

internal enum class BodyFontScript {
    CHINESE,
    LATIN,
    /** 其他或无法确定的语言：始终系统默认。 */
    SYSTEM,
}

internal class ReaderFontFace(
    val font: ReaderBodyFont,
    val key: String,
    private val regular: Typeface,
    private val bold: Typeface,
    private val italic: Typeface,
    private val boldItalic: Typeface,
) {
    val regularTypeface: Typeface get() = regular

    fun typeface(bold: Boolean, italic: Boolean): Typeface = when {
        bold && italic -> boldItalic
        bold -> this.bold
        italic -> this.italic
        else -> regular
    }

    fun naturalLineHeight(fontPx: Float): Float {
        val paint = Paint().apply {
            textSize = fontPx
            typeface = regular
        }
        val metrics = paint.fontMetrics
        return metrics.descent - metrics.ascent
    }
}

internal object ReaderFontFaces {
    /** 与升级前 `regularTypeface` 完全一致的构造路径，保证系统默认零变化。 */
    val system: ReaderFontFace by lazy {
        val regular = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        ReaderFontFace(
            font = ReaderBodyFont.SYSTEM,
            key = ReaderBodyFont.SYSTEM.storageId,
            regular = regular,
            bold = readerTypeface(regular, bold = true, italic = false),
            italic = readerTypeface(regular, bold = false, italic = true),
            boldItalic = readerTypeface(regular, bold = true, italic = true),
        )
    }

    fun synthetic(font: ReaderBodyFont, regular: Typeface, key: String = font.storageId): ReaderFontFace =
        ReaderFontFace(
            font = font,
            key = key,
            regular = regular,
            bold = readerTypeface(regular, bold = true, italic = false),
            italic = readerTypeface(regular, bold = false, italic = true),
            boldItalic = readerTypeface(regular, bold = true, italic = true),
        )
}

internal class ReaderFontSet private constructor(
    val chineseFont: ReaderBodyFont,
    val englishFont: ReaderBodyFont,
    private val faces: Map<ReaderBodyFont, ReaderFontFace>,
) {
    val key: String = "zh=${chineseFont.storageId};en=${englishFont.storageId}"

    private val naturalLineHeights = ConcurrentHashMap<Long, Float>()

    fun face(font: ReaderBodyFont): ReaderFontFace =
        if (font == ReaderBodyFont.SYSTEM) ReaderFontFaces.system else faces[font] ?: ReaderFontFaces.system

    fun isAvailable(font: ReaderBodyFont): Boolean =
        font == ReaderBodyFont.SYSTEM || faces.containsKey(font)

    fun naturalLineHeight(font: ReaderBodyFont, fontPx: Float): Float {
        val face = face(font)
        val cacheKey = (face.key.hashCode().toLong() shl 32) or (fontPx.toRawBits().toLong() and 0xFFFF_FFFFL)
        return naturalLineHeights.getOrPut(cacheKey) { face.naturalLineHeight(fontPx) }
    }

    companion object {
        val SYSTEM = ReaderFontSet(ReaderBodyFont.SYSTEM, ReaderBodyFont.SYSTEM, emptyMap())

        fun of(
            chineseFont: ReaderBodyFont,
            englishFont: ReaderBodyFont,
            faces: Map<ReaderBodyFont, ReaderFontFace>,
        ): ReaderFontSet = ReaderFontSet(chineseFont, englishFont, faces)
    }
}

/** 设置面板始终展示完整列表。只有选中或恢复偏好时才加载字形。 */
internal object ReaderFonts {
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

    fun resolve(
        resources: Resources,
        settings: ReaderSettings,
        previous: ReaderFontSet = ReaderFontSet.SYSTEM,
    ): ReaderFontSet {
        fun selected(font: ReaderBodyFont, candidates: List<ReaderBodyFont>): ReaderFontFace? {
            if (font !in candidates) return null
            if (previous.isAvailable(font)) return previous.face(font)
            return try {
                load(resources, font)
            } catch (_: Resources.NotFoundException) {
                null
            }
        }

        val chinese = selected(settings.chineseFont, CHINESE_CANDIDATES)
        val english = selected(settings.englishFont, LATIN_CANDIDATES)
        if (chinese == null && english == null) return ReaderFontSet.SYSTEM
        return ReaderFontSet.of(
            chinese?.font ?: ReaderBodyFont.SYSTEM,
            english?.font ?: ReaderBodyFont.SYSTEM,
            listOfNotNull(chinese, english).associateBy { it.font },
        )
    }

    private fun load(resources: Resources, font: ReaderBodyFont): ReaderFontFace = when (font) {
        ReaderBodyFont.SYSTEM -> ReaderFontFaces.system
        ReaderBodyFont.SOURCE_HAN_SERIF ->
            ReaderFontFaces.synthetic(font, resources.getFont(R.font.source_han_serif_cn_regular))
        ReaderBodyFont.SOURCE_HAN_SANS ->
            ReaderFontFaces.synthetic(font, resources.getFont(R.font.source_han_sans_cn_regular))
        ReaderBodyFont.CHARIS_SIL -> ReaderFontFace(
            font, font.storageId,
            regular = resources.getFont(R.font.charissil_regular),
            bold = resources.getFont(R.font.charissil_bold),
            italic = resources.getFont(R.font.charissil_italic),
            boldItalic = resources.getFont(R.font.charissil_bolditalic),
        )
        ReaderBodyFont.YRSA -> ReaderFontFace(
            font, font.storageId,
            regular = resources.getFont(R.font.yrsa_regular),
            bold = resources.getFont(R.font.yrsa_bold),
            italic = resources.getFont(R.font.yrsa_italic),
            boldItalic = resources.getFont(R.font.yrsa_bolditalic),
        )
    }
}

/** 只在选择变化时从 APK 后台读取。切换期间继续使用当前字体，完成后一次重排。 */
@Composable
internal fun rememberReaderFonts(settings: ReaderSettings): ReaderFontSet {
    val resources = LocalContext.current.resources
    return produceState(ReaderFontSet.SYSTEM, resources, settings.chineseFont, settings.englishFont) {
        val previous = value
        value = withContext(Dispatchers.IO) { ReaderFonts.resolve(resources, settings, previous) }
    }.value
}
