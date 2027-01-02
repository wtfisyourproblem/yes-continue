package org.ao3reader.platform

import android.graphics.Paint
import android.graphics.text.LineBreaker
import android.graphics.text.MeasuredText
import android.icu.text.BreakIterator
import android.os.Build
import java.text.Normalizer
import java.util.Locale

internal actual fun graphemeClusterBoundaries(text: String, languageTag: String?): IntArray {
    if (text.isEmpty()) return intArrayOf(0)
    val locale = languageTag?.takeIf { it.isNotBlank() }?.let(Locale::forLanguageTag) ?: Locale.CHINA
    val it = BreakIterator.getCharacterInstance(locale)
    it.setText(text)
    val stops = IntArray(text.length + 1)
    var count = 0
    var p = it.first()
    while (p != BreakIterator.DONE) {
        stops[count++] = p
        p = it.next()
    }
    return if (count > 0) stops.copyOf(count) else intArrayOf(0, text.length)
}

internal actual fun platformWordBoundaryAt(text: String, index: Int, languageTag: String?): IntArray? {
    if (text.isEmpty() || index !in text.indices) return null
    val locale = languageTag?.takeIf { it.isNotBlank() }?.let(Locale::forLanguageTag) ?: Locale.getDefault()
    val iterator = BreakIterator.getWordInstance(locale)
    iterator.setText(text)
    val start = iterator.preceding(index + 1)
    val end = iterator.following(index)
    if (start == BreakIterator.DONE || end == BreakIterator.DONE || end <= start) return null
    return intArrayOf(start, end)
}

internal actual fun lineBreakOpportunities(text: String, languageTag: String?): BooleanArray {
    val breaks = BooleanArray(text.length + 1)
    if (text.isEmpty()) {
        breaks[0] = true
        return breaks
    }
    val locale = languageTag?.takeIf { it.isNotBlank() }?.let(Locale::forLanguageTag) ?: Locale.ROOT
    val it = BreakIterator.getLineInstance(locale)
    it.setText(text)
    var boundary = it.first()
    while (boundary != BreakIterator.DONE) {
        if (boundary in breaks.indices) breaks[boundary] = true
        boundary = it.next()
    }
    breaks[0] = true
    breaks[text.length] = true
    return breaks
}

internal actual fun lineBreakBoundaries(text: String, languageTag: String?): IntArray {
    if (text.isEmpty()) return intArrayOf(0)
    val locale = languageTag?.takeIf { it.isNotBlank() }?.let(Locale::forLanguageTag) ?: Locale.ROOT
    val it = BreakIterator.getLineInstance(locale)
    it.setText(text)
    val out = ArrayList<Int>(text.length / 4 + 2)
    var boundary = it.first()
    while (boundary != BreakIterator.DONE) {
        out += boundary
        boundary = it.next()
    }
    if (out.isEmpty() || out.first() != 0) out.add(0, 0)
    if (out.last() != text.length) out += text.length
    return out.toIntArray()
}

internal actual fun normalizeNfc(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFC)

internal actual fun platformSystemHyphenationBreaks(text: String, languageTag: String): BooleanArray? {
    if (Build.VERSION.SDK_INT < 29 || text.length < 5 || '\uFFFC' in text) return null
    val locale = languageTag.takeIf { it.isNotBlank() }?.let(Locale::forLanguageTag) ?: return null
    val paint = Paint().apply {
        textSize = 48f
        textLocale = locale
    }
    val out = BooleanArray(text.length + 1)
    var found = false
    runCatching {
        val measured = MeasuredText.Builder(text.toCharArray())
            .appendStyleRun(paint, text.length, false)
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
        val constraints = LineBreaker.ParagraphConstraints().apply { width = 320f }
        val lines = breaker.computeLineBreaks(measured, constraints, 0)
        for (line in 0 until lines.lineCount - 1) {
            if (lines.getEndLineHyphenEdit(line) != Paint.END_HYPHEN_EDIT_INSERT_HYPHEN ||
                lines.getStartLineHyphenEdit(line + 1) != Paint.START_HYPHEN_EDIT_NO_EDIT
            ) continue
            val at = lines.getLineBreakOffset(line)
            if (at in 2..text.length - 2 && (at - 2..at + 1).all { text[it].isLetter() }) {
                out[at] = true
                found = true
            }
        }
    }
    return if (found) out else null
}
