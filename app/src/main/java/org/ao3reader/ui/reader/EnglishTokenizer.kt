package org.ao3reader.ui.reader

import java.text.BreakIterator
import java.util.Locale

internal enum class EnglishAtomKind {
    Word,
    Space,
    Tab,
    NoBreakSpace,
    SoftHyphen,
    Object,
}

internal class EnglishAtom(
    val start: Int,
    val end: Int,
    val kind: EnglishAtomKind,
    val styleIndex: Int,
    val width: Float,
    val breakAfter: Boolean,
    val graphemes: IntArray,
    val objectSpan: LayoutObject? = null,
    val autoHyphen: Boolean = false,
    /** 仅标点可非零。width 已扣掉左右空白，字形原点左移此值，光标仍沿占位边界前进。 */
    val leadingTrim: Float = 0f,
)

internal class EnglishSegment(val start: Int, val end: Int)

/** 英文切分：字符簇 → 行断点 → 原子（词 / 空白 / 标点 / 软连字符 / 对象）。 */
internal object EnglishTokenizer {

    fun splitSegments(text: String): List<EnglishSegment> {
        val out = ArrayList<EnglishSegment>()
        var start = 0
        for (i in text.indices) {
            if (text[i] == '\n') {
                out += EnglishSegment(start, i)
                start = i + 1
            }
        }
        out += EnglishSegment(start, text.length)
        if (out.size > 1 && text.endsWith('\n') && out.last().let { it.start == it.end }) {
            out.removeAt(out.lastIndex)
        }
        return out
    }

    fun tokenize(
        text: String,
        segment: EnglishSegment,
        measurer: EnglishTextMeasurer,
        locale: Locale,
        objects: List<LayoutObject>,
        cancel: LayoutCancelToken? = null,
    ): List<EnglishAtom> {
        val s = segment.start.coerceIn(0, text.length)
        val e = segment.end.coerceIn(s, text.length)
        if (s >= e) return emptyList()

        val graphemes = boundaries(text, s, e, locale, line = false)
        val lineBreaks = boundaries(text, s, e, locale, line = true)
        val objectByStart = HashMap<Int, LayoutObject>(objects.size)
        for (obj in objects) objectByStart[obj.range.start] = obj

        val atoms = ArrayList<EnglishAtom>()
        var atomStart = -1
        var atomEnd = -1
        var atomKind = EnglishAtomKind.Word
        var atomStyle = 0
        var atomObject: LayoutObject? = null
        val atomGraphemes = ArrayList<Int>()

        fun closeAtom() {
            if (atomStart < 0) return
            val kind = atomKind
            val width = when (kind) {
                EnglishAtomKind.SoftHyphen -> 0f
                EnglishAtomKind.Object -> atomObject?.advance ?: 0f
                EnglishAtomKind.Tab -> maxOf(
                    measurer.advance(atomStart, atomEnd),
                    measurer.spaceWidth(atomStyle) * 4f,
                )
                else -> measurer.advance(atomStart, atomEnd)
            }
            val endsAtBreak = lineBreaks.binarySearch(atomEnd) >= 0
            val breakAfter = when (kind) {
                EnglishAtomKind.Space, EnglishAtomKind.Tab, EnglishAtomKind.SoftHyphen -> true
                else -> endsAtBreak || atomEnd >= e
            }
            atoms += EnglishAtom(
                start = atomStart,
                end = atomEnd,
                kind = kind,
                styleIndex = atomStyle,
                width = width,
                breakAfter = breakAfter,
                graphemes = atomGraphemes.toIntArray(),
                objectSpan = atomObject,
            )
            atomStart = -1
            atomEnd = -1
            atomObject = null
            atomGraphemes.clear()
        }

        var i = 0
        while (i < graphemes.size - 1) {
            cancel?.checkpoint()
            val gStart = graphemes[i]
            val gEnd = graphemes[i + 1]
            val kind = classify(text, gStart, gEnd, objectByStart)
            val style = measurer.styleAt(gStart)
            val styleChanged = measurer.isStyleBoundary(gStart)
            val previousBreak = i > 0 && lineBreaks.binarySearch(gStart) >= 0
            val kindChanged = atomStart >= 0 && atomKind != kind
            val specialIsolated = atomStart >= 0 &&
                (kind == EnglishAtomKind.SoftHyphen || kind == EnglishAtomKind.Object)
            if (atomStart >= 0 && (styleChanged || previousBreak || kindChanged || specialIsolated)) {
                closeAtom()
            }
            if (atomStart < 0) {
                atomStart = gStart
                atomKind = kind
                atomStyle = style
                atomObject = if (kind == EnglishAtomKind.Object) objectByStart[gStart] else null
                atomGraphemes += gStart
            }
            atomEnd = gEnd
            atomGraphemes += gEnd
            // 软连字符与对象必须各自独立成原子。
            if (kind == EnglishAtomKind.SoftHyphen || kind == EnglishAtomKind.Object) {
                closeAtom()
            }
            i++
        }
        closeAtom()
        return atoms
    }

    private fun classify(
        text: String,
        start: Int,
        end: Int,
        objectByStart: Map<Int, LayoutObject>,
    ): EnglishAtomKind {
        if (end - start == 1) {
            when (text[start]) {
                '\u00AD' -> return EnglishAtomKind.SoftHyphen
                '\uFFFC' -> return EnglishAtomKind.Object
            }
        }
        if (objectByStart.containsKey(start)) return EnglishAtomKind.Object
        var allSpace = true
        var allTab = true
        var allNoBreak = true
        for (i in start until end) {
            val c = text[i]
            if (c != ' ') allSpace = false
            if (c != '\t') allTab = false
            if (!isNoBreakSpace(c)) allNoBreak = false
        }
        return when {
            allSpace -> EnglishAtomKind.Space
            allTab -> EnglishAtomKind.Tab
            allNoBreak -> EnglishAtomKind.NoBreakSpace
            else -> EnglishAtomKind.Word
        }
    }

    private fun isNoBreakSpace(c: Char): Boolean =
        c == '\u00A0' || c == '\u202F' || c == '\u2007' || c == '\u2060'

    private fun boundaries(
        text: String,
        start: Int,
        end: Int,
        locale: Locale,
        line: Boolean,
    ): IntArray {
        val slice = text.substring(start, end)
        val iterator = if (line) BreakIterator.getLineInstance(locale)
        else BreakIterator.getCharacterInstance(locale)
        iterator.setText(slice)
        val out = ArrayList<Int>()
        var p = iterator.first()
        while (p != BreakIterator.DONE) {
            out += start + p
            p = iterator.next()
        }
        if (out.isEmpty() || out.first() != start) out.add(0, start)
        if (out.last() != end) out += end
        return out.toIntArray()
    }
}
