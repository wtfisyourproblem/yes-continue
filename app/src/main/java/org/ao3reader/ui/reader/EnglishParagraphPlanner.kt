package org.ao3reader.ui.reader

import kotlin.math.max
import kotlin.math.min

/** 只调整空白宽度，绘制和选区沿用原词字形。 */
internal class EnglishParagraphPlanner(
    private val text: String,
    private val atoms: List<EnglishAtom>,
    private val legal: BooleanArray,
    private val meter: EnglishTextMeasurer,
    private val em: Float,
    private val cancel: LayoutCancelToken?,
) {
    class Row(
        val atoms: List<EnglishAtom>, val visibleEnd: Int, val naturalSpace: Float,
        val spaces: Int, val extra: Float, val punctuation: Float,
    )

    // 词内断行时，相邻两行共享同一个单词原子。
    private class Stop(
        val index: Int, val offset: Int, val split: Boolean,
        val before: Double, val after: Double, val spaces: Int, val marks: Int,
        val spaceWidth: Double,
    ) {
        val cost = FloatArray(3) { Float.POSITIVE_INFINITY }
        val next = IntArray(3) { -1 }
        val extras = FloatArray(3)
        val punctuation = FloatArray(3)
    }

    private fun stops(): List<Stop> {
        val points = ArrayList<Stop>()
        var width = 0.0
        var spaces = 0
        var marks = 0
        var whitespace = 0.0
        points += Stop(0, atoms.first().start, false, 0.0, 0.0, 0, 0, 0.0)
        for ((i, atom) in atoms.withIndex()) {
            cancel?.checkpoint()
            if (atom.kind == EnglishAtomKind.Space) {
                points += Stop(i + 1, atom.end, false, width, width + atom.width, spaces, marks, whitespace)
                spaces++
                if (text[atom.start - 1] in ".,") marks++
                whitespace += atom.width
            } else {
                for (cut in atom.graphemes) {
                    if (cut <= atom.start || cut >= atom.end || !legal[cut]) continue
                    val left = meter.advance(atom.start, cut) + meter.hyphen(atom.styleIndex).reservedWidth
                    val right = meter.advance(cut, atom.end)
                    points += Stop(i, cut, true, width + left, width + atom.width - right, spaces, marks, whitespace)
                }
                if (atom.breakAfter && i < atoms.lastIndex && atoms[i + 1].kind == EnglishAtomKind.Word) {
                    points += Stop(i + 1, atom.end, false, width + atom.width, width + atom.width, spaces, marks, whitespace)
                }
            }
            width += atom.width
        }
        points += Stop(atoms.size, atoms.last().end, false, width, width, spaces, marks, whitespace)
        points.last().cost.fill(0f)
        return points
    }

    private fun afterSpace(s: Stop) = s.index > 0 && atoms[s.index - 1].kind == EnglishAtomKind.Space && !s.split

    private fun fragment(atom: EnglishAtom, start: Int, end: Int): EnglishAtom {
        if (start == atom.start && end == atom.end) return atom
        val g = atom.graphemes
        return EnglishAtom(start, end, atom.kind, atom.styleIndex, meter.advance(start, end),
            atom.breakAfter, g.copyOfRange(g.binarySearch(start), g.binarySearch(end) + 1),
            autoHyphen = end < atom.end)
    }

    /** 逆向动态规划以此前连续断词的行数为状态，超出预算时回退到逐行排版。 */
    fun plan(width: Float, indent: Float): List<Row>? {
        val base = meter.spaceWidth(0)
        if (width <= indent || atoms.size !in 3..4096 || atoms.first().kind != EnglishAtomKind.Word ||
            atoms.last().kind != EnglishAtomKind.Word || atoms.any {
                it.kind != EnglishAtomKind.Word && (it.kind != EnglishAtomKind.Space ||
                    it.end != it.start + 1 || text[it.start] != ' ' || it.width < .33f * base + .045f * em)
            }) return null
        val points = stops()
        var budget = EnglishLayoutTuning.operationBudget(atoms.last().end - atoms.first().start)
        for (i in points.lastIndex - 1 downTo 0) {
            cancel?.checkpoint()
            val a = points[i]
            val target = width - if (i == 0) indent else 0f
            val skip = afterSpace(a)
            val prev = if (skip) atoms[a.index - 1] else null
            for (j in i + 1..points.lastIndex) {
                if (--budget < 0) return null
                val b = points[j]
                val final = j == points.lastIndex
                val n = b.spaces - a.spaces - if (skip) 1 else 0
                if (n <= 0 && !final) continue
                val marks = b.marks - a.marks - if (prev != null && text[prev.start - 1] in ".,") 1 else 0
                val natural = (b.before - a.after).toFloat()
                val diff = target - natural
                val punct = if (final || marks == 0) 0f else (diff / marks).coerceIn(-.045f * em, .055f * em)
                val extra = if (final) 0f else (diff - marks * punct) / n
                if (diff < -target && !b.split) break
                if (extra < -.33f * base || final && diff < 0f) continue
                val x = extra / base
                val excess = max(0f, x - 1f)
                val penalty = if (final) max(0f, .32f - natural / target) * 18f else
                    .35f + x * x * (if (x < 0) 15f else 5f) + max(0f, x - .55f) * 4f +
                        excess * excess * excess * 24f + (if (x > 1f) n * 1.8f else 0f)
                for (prior in 0..2) {
                    val score = penalty + if (b.split) .38f + prior * .4f + b.cost[min(2, prior + 1)] else b.cost[0]
                    if (score < a.cost[prior]) {
                        a.cost[prior] = score
                        a.next[prior] = j
                        a.extras[prior] = extra
                        a.punctuation[prior] = punct
                    }
                }
            }
        }
        // 选定断点后再生成单词片段。
        val rows = ArrayList<Row>()
        var cursor = 0
        var streak = 0
        while (cursor < points.lastIndex) {
            cancel?.checkpoint()
            val a = points[cursor]
            val next = a.next[streak]
            if (next < 0) return null
            val b = points[next]
            val end = b.index + if (b.split) 1 else 0
            val parts = (a.index until end).map { k ->
                val atom = atoms[k]
                fragment(atom, max(a.offset, atom.start), min(b.offset, atom.end))
            }
            val visible = if (afterSpace(b)) atoms[b.index - 1].start else b.offset
            val skip = afterSpace(a)
            val spaces = b.spaces - a.spaces - if (skip) 1 else 0
            val natural = (b.spaceWidth - a.spaceWidth).toFloat() - if (skip) atoms[a.index - 1].width else 0f
            rows += Row(parts, visible, natural, spaces, a.extras[streak], a.punctuation[streak])
            cursor = next
            streak = if (b.split) min(2, streak + 1) else 0
        }
        return rows
    }
}
