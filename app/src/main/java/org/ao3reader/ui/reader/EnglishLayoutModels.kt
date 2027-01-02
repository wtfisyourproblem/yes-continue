package org.ao3reader.ui.reader

import android.text.TextPaint

/** 英文自绘排版的能力预检失败原因。 */
internal enum class EnglishFallbackReason {
    NOT_CONFIRMED_ENGLISH,
    PREFORMATTED,
    BIDI_REQUIRED,
    UNSUPPORTED_SPAN,
    UNSUPPORTED_OBJECT,
    UNSUPPORTED_AUTHOR_STYLE,
    INVALID_METRICS,
    OPERATION_BUDGET_EXCEEDED,
    INTERNAL_INVARIANT,
}

internal data class EnglishCapabilityResult(
    val supported: Boolean,
    val reason: EnglishFallbackReason? = null,
    val detail: String? = null,
) {
    companion object {
        val OK = EnglishCapabilityResult(true)
    }
}

internal class EnglishStyle(
    val fontSizePx: Float,
    val paint: TextPaint,
    val ascent: Float,
    val descent: Float,
)

internal class EnglishRun(
    val start: Int,
    val end: Int,
    val x: Float,
    val advance: Float,
    val styleIndex: Int,
    val isObject: Boolean = false,
    /** 生成内容（连字符）的显示文本；正常 run 为 null，绘制时取原文切片。 */
    val displayOverride: String? = null,
    val scaleX: Float = 1f,
)

internal class EnglishLine(
    val start: Int,
    val end: Int,
    val visibleEnd: Int,
    val top: Int,
    val bottom: Int,
    val baseline: Int,
    val contentLeft: Float,
    val visualRight: Float,
    val naturalSpace: Float,
    val spaceCount: Int,
    val justified: Boolean,
    val generatedHyphenAt: Int,
    val generatedHyphenEnd: Int,
    val hyphenX: Float,
    val hyphenAdvance: Float,
    val hyphenStyle: Int,
    val runs: List<EnglishRun>,
    val clusterOffsets: IntArray,
    val clusterXs: FloatArray,
)

internal object EnglishLayoutTuning {
    const val VERSION = 8

    const val WIDTH_EPSILON = 0.5f

    // MixedLineBreaker only. English paragraphs use EnglishLinePlanner (also 1.8x).
    private const val MIXED_SPACE_RATIO = 1.8f

    fun preferredSpaceExtra(naturalSpace: Float, spaceCount: Int): Float =
        (MIXED_SPACE_RATIO - 1f) * naturalSpace * spaceCount

    const val MIN_OPERATION_BUDGET = 4096
    const val MAX_OPERATION_BUDGET = 200_000
    const val OPERATIONS_PER_CHAR = 32

    fun operationBudget(charCount: Int): Int =
        (charCount * OPERATIONS_PER_CHAR).coerceIn(MIN_OPERATION_BUDGET, MAX_OPERATION_BUDGET)
}
