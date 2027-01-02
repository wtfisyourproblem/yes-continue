package org.ao3reader.core.model

import kotlin.math.abs
import kotlin.math.min

/** Widths are measured by the platform. Offsets always refer to the original UTF-16 text. */
class EnglishLinePlanner(
    private val text: String,
    private val tokens: List<Token>,
    private val legal: BooleanArray,
    private val measure: (token: Int, from: Int, to: Int) -> Float,
    private val checkpoint: () -> Unit = {},
    private val shortBreaks: BooleanArray? = null,
) {
    enum class Kind { WORD, SPACE, FIXED, SOFT_HYPHEN }

    class Token(
        val start: Int, val end: Int, val width: Float, val kind: Kind,
        val breakAfter: Boolean, val boundaries: IntArray, val hyphen: Float,
    )

    class Row(
        val first: Int, val last: Int, val start: Int, val end: Int, val visibleEnd: Int,
        val hyphenated: Boolean, val justified: Boolean,
        val spaceRatio: Float, val markedRatio: Float, val wordScale: Float,
    ) {
        fun spaceWidth(natural: Float, afterMark: Boolean): Float =
            natural * (if (afterMark) markedRatio else spaceRatio)
    }

    companion object {
        const val MAX_SPACE_RATIO = 1.8f
        private const val MIN_SPACE_RATIO = 0.67f
    }

    private class Path(
        val previous: Path?, val row: Row?, val forced: Int, val cost: Float, val streak: Int,
    )

    private val start = tokens.first().start
    private val end = tokens.last().end

    /** Only open arbitrary grapheme cuts if the whole segment cannot use normal breaks. */
    fun plan(width: Float, indent: Float, continues: Boolean): List<Row> {
        if (tokens.size <= 4096 && end - start <= 16384) {
            optimal(width, indent, continues, false)?.let { return it }
            optimal(width, indent, continues, true)?.let { return it }
        }
        // Keep the same bounds for long paragraphs, exhausted budgets and discrete glyph widths.
        val rows = ArrayList<Row>()
        var pos = start
        var first = 0
        while (pos < end) {
            checkpoint()
            val target = (width - if (pos == start) indent else 0f).coerceAtLeast(1f)
            var best: Row? = null
            var bestCost = Float.POSITIVE_INFINITY
            scan(first, pos, target, continues, arbitrary = true, fitResidual = true) { row, forced, cost ->
                val scaleError = abs(row.wordScale - 1f)
                val score = cost + (if (forced) 10f else 0f) +
                    (if (scaleError > 0.00001f) 100f + scaleError * 10000f else 0f)
                if (score < bestCost) {
                    bestCost = score
                    best = row
                }
            }
            val row = checkNotNull(best)
            rows += row
            pos = row.end
            first = if (pos == tokens[row.last].end) row.last + 1 else row.last
        }
        return rows
    }

    /** Forward DP visits only reachable starts. Keep separate costs for consecutive hyphens. */
    private fun optimal(width: Float, indent: Float, continues: Boolean, arbitrary: Boolean): List<Row>? {
        val paths = arrayOfNulls<Array<Path?>>(end - start + 1)
        paths[0] = arrayOf(Path(null, null, 0, 0f, 0), null, null)
        var budget = ((end - start) * 32).coerceIn(4096, 200_000)
        var first = 0
        for (pos in start until end) {
            val prior = paths[pos - start] ?: continue
            checkpoint()
            while (tokens[first].end <= pos) first++
            val target = width - if (pos == start) indent else 0f
            if (target <= 0f) return null
            budget -= scan(first, pos, target, continues, arbitrary, false) { row, forced, cost ->
                val next = paths[row.end - start] ?: arrayOfNulls<Path>(3).also { paths[row.end - start] = it }
                for (p in prior) {
                    if (p == null) continue
                    val streak = if (row.hyphenated) min(2, p.streak + 1) else 0
                    val count = p.forced + if (forced) 1 else 0
                    val score = p.cost + cost + if (row.hyphenated) 0.4f * p.streak else 0f
                    val old = next[streak]
                    if (old == null || count < old.forced || count == old.forced && score < old.cost) {
                        next[streak] = Path(p, row, count, score, streak)
                    }
                }
            }
            if (budget < 0) return null
        }
        var path = paths.last()?.filterNotNull()?.minWithOrNull(compareBy<Path> { it.forced }.thenBy { it.cost })
            ?: return null
        val result = ArrayList<Row>()
        while (true) {
            result += path.row ?: break
            path = path.previous ?: break
        }
        result.reverse()
        return result
    }

    private fun scan(
        first: Int, from: Int, target: Float, continues: Boolean, arbitrary: Boolean, fitResidual: Boolean,
        offer: (Row, Boolean, Float) -> Unit,
    ): Int {
        var work = 0
        var words = 0f
        var fixed = 0f
        var spaces = 0f
        var marked = 0f
        var visible = from
        var emitted = false

        fun candidate(last: Int, to: Int, visibleEnd: Int, wordWidth: Float, hyphen: Float, forced: Boolean) {
            // Punctuation may share a token with a word, or have its own style span.
            // A cut outside the letters must not leave a dangling quote or a line starting with ".".
            if (forced && (text[to] in ".,;:!?…)]}”’»\"'" || text[to - 1] in "([{“‘«\"'")) return
            val final = to == end && !continues
            val natural = fixed + wordWidth + hyphen + spaces
            val diff = target - natural
            val extra = if (final) 0f else diff.coerceIn(
                (MIN_SPACE_RATIO - 1f) * spaces, (MAX_SPACE_RATIO - 1f) * spaces,
            )
            val residual = if (final && diff >= 0f) 0f else diff - extra
            if (abs(residual) > 0.0001f && !fitResidual) return
            // A whole grapheme can be wider than the remaining slack. Scale only the word
            // runs, never the spaces, objects or the reserved hyphen ink.
            val scale = if (wordWidth > 0f && abs(residual) > 0.0001f) {
                ((wordWidth + residual) / wordWidth).coerceAtLeast(0.001f)
            } else 1f
            val x = if (spaces > 0f) extra / spaces else 0f
            val ratio = (1f + x).coerceIn(MIN_SPACE_RATIO, MAX_SPACE_RATIO)
            // Allocate a little more slack after punctuation, bounded per individual space.
            val plain = spaces - marked
            val bonus = if (marked > 0f && plain > 0f && x > 0f) {
                minOf(0.18f, MAX_SPACE_RATIO - ratio, x * plain / marked)
            } else 0f
            val plainRatio = if (bonus > 0f) ratio - bonus * marked / plain else ratio
            val penalty = if (final) (0.32f - natural / target).coerceAtLeast(0f) * 18f
                else 0.35f + x * x * (if (x < 0f) 15f else 5f)
            val row = Row(first, last, from, to, visibleEnd, hyphen > 0f, !final,
                plainRatio, min(MAX_SPACE_RATIO, ratio + bonus), scale)
            // In the relaxed pass a dictionary cut in a five-letter word outranks a
            // non-dictionary cut. Avoid stranding punctuation when other cuts fit.
            val short = forced && shortBreaks?.get(to) == true
            val cutCost = when {
                short -> 2f
                forced && (!text[to - 1].isLetter() || !text[to].isLetter()) -> 5f
                hyphen > 0f -> 0.38f
                else -> 0f
            }
            offer(row, forced && !short, penalty + cutCost)
            emitted = true
        }

        var i = first
        while (i < tokens.size) {
            work++
            val t = tokens[i]
            val s = maxOf(from, t.start)
            if (t.kind == Kind.SPACE) {
                var j = i
                while (j < tokens.lastIndex && tokens[j + 1].kind == Kind.SPACE) j++
                if (visible > from || j == tokens.lastIndex) {
                    candidate(j, tokens[j].end, visible, words, 0f, false)
                }
                for (k in i..j) {
                    val space = tokens[k]
                    spaces += space.width
                    if (space.start > 0 && text[space.start - 1] in ".,") marked += space.width
                }
                i = j + 1
                continue
            }
            val next = tokens.getOrNull(i + 1)
            val minWidth = fixed + words + MIN_SPACE_RATIO * spaces
            if (t.kind == Kind.WORD) {
                // Skip shaping prefixes that cannot reach the right edge even at maximum spacing.
                val maxWidth = words + fixed + t.width + t.hyphen + spaces * MAX_SPACE_RATIO
                if (maxWidth >= target || fitResidual && maxWidth >= target * 0.90f) {
                    val boundaries = t.boundaries
                    val begin = if (s == t.start) 1 else boundaries.asList().binarySearch(s) + 1
                    for (k in begin until boundaries.lastIndex) {
                        val cut = boundaries[k]
                        if (!arbitrary && !legal[cut]) continue
                        work++
                        val left = measure(i, s, cut)
                        candidate(i, cut, cut, words + left, t.hyphen, !legal[cut])
                        if (minWidth + left > target && (!fitResidual || emitted)) return work
                    }
                }
                words += if (s == t.start) t.width else measure(i, s, t.end)
                visible = t.end
            } else if (t.kind == Kind.FIXED) {
                fixed += t.width
                visible = t.end
            }
            if (next == null) {
                candidate(i, t.end, visible, words, 0f, false)
            } else if (next.kind != Kind.SPACE) {
                if (t.breakAfter) {
                    val h = if (t.kind == Kind.SOFT_HYPHEN) t.hyphen else 0f
                    candidate(i, t.end, visible, words, h, false)
                } else if (t.kind == Kind.WORD && next.kind == Kind.WORD && (arbitrary || legal[t.end])) {
                    // A style change can split a single word into several tokens.
                    candidate(i, t.end, visible, words, t.hyphen, !legal[t.end])
                }
            }
            if (words + fixed + spaces * MIN_SPACE_RATIO > target && (!fitResidual || emitted) &&
                next?.kind != Kind.SPACE
            ) break
            i++
        }
        return work
    }
}
