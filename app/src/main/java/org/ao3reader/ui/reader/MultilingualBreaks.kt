package org.ao3reader.ui.reader

import android.graphics.Paint
import android.graphics.text.LineBreaker
import android.graphics.text.MeasuredText
import android.icu.text.BreakIterator
import android.os.Build
import androidx.annotation.RequiresApi
import java.util.Locale

internal val MULTILINGUAL_BODY_LANGUAGES = setOf(
    "fr", "de", "ru", "es", "pt", "it", "el", "ja", "ko",
    "uk", "pl", "nl", "tr", "id", "vi",
)

/** 断行机会与连字符分开。ICU 行边界允许折行，已覆盖语言按单词查询离线规则， 其他语言只接受系统建议的连字符。全部索引相对于同一显式行，最终由混排器把关簇边界。 */
internal class MultilingualBreaks(
    text: String,
    segment: EnglishSegment,
    val locale: Locale,
    measurer: EnglishTextMeasurer,
    width: Float,
) {
    private val start = segment.start
    private val breaks = BooleanArray(segment.end - start + 1)
    private val hyphens = BooleanArray(breaks.size)
    val local: Boolean
    val japanese = locale.language == "ja"
    val korean = locale.language == "ko"

    init {
        val value = text.substring(start, segment.end)
        val iterator = BreakIterator.getLineInstance(locale)
        iterator.setText(value)
        var boundary = iterator.first()
        while (boundary != BreakIterator.DONE) {
            breaks[boundary] = true
            boundary = iterator.next()
        }
        local = value.length >= 5 && HyphenationRepository.collect(locale.language, value, hyphens)
        if (!local && !japanese && !korean && Build.VERSION.SDK_INT >= 29 && width > 0f &&
            value.length >= 5 && '\uFFFC' !in value
        ) {
            val paint = measurer.styles[measurer.styleAt(start)].paint
            if (paint.measureText(value) > width) {
                try {
                    collectHyphens(value, paint, width)
                } catch (_: IllegalArgumentException) {
                }
            }
        }
    }

    fun canBreak(at: Int) = breaks[at - start]
    fun canHyphenate(at: Int) = hyphens[at - start]

    @RequiresApi(29)
    private fun collectHyphens(value: String, paint: Paint, width: Float) {
        val measured = MeasuredText.Builder(value.toCharArray())
            .appendStyleRun(paint, value.length, false)
            .apply {
                if (Build.VERSION.SDK_INT >= 33) {
                    setComputeHyphenation(MeasuredText.Builder.HYPHENATION_MODE_NORMAL)
                } else {
                    @Suppress("DEPRECATION")
                    setComputeHyphenation(true)
                }
            }
            .setComputeLayout(false)
            .build()
        val breaker = LineBreaker.Builder()
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_HIGH_QUALITY)
            .setHyphenationFrequency(LineBreaker.HYPHENATION_FREQUENCY_FULL)
            .build()
        val constraints = LineBreaker.ParagraphConstraints().apply { this.width = width }
        val lines = breaker.computeLineBreaks(measured, constraints, 0)
        for (line in 0 until lines.lineCount - 1) {
            if (lines.getEndLineHyphenEdit(line) != Paint.END_HYPHEN_EDIT_INSERT_HYPHEN ||
                lines.getStartLineHyphenEdit(line + 1) != Paint.START_HYPHEN_EDIT_NO_EDIT
            ) continue
            val at = lines.getLineBreakOffset(line)
            if (at in 2..value.length - 2 && (at - 2..at + 1).all { value[it].isLetter() }) {
                hyphens[at] = true
            }
        }
    }
}
