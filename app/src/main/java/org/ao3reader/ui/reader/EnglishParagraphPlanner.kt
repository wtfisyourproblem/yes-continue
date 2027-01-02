package org.ao3reader.ui.reader

import org.ao3reader.core.model.EnglishLinePlanner
import org.ao3reader.core.model.EnglishLinePlanner.Kind

/** Adapt Android's shaped atoms to the shared planner without inserting hyphens in the source. */
internal class EnglishParagraphPlanner(
    private val text: String,
    private val atoms: List<EnglishAtom>,
    private val legal: BooleanArray,
    private val shortBreaks: BooleanArray,
    private val meter: EnglishTextMeasurer,
    private val cancel: LayoutCancelToken?,
) {
    fun plan(width: Float, indent: Float, continues: Boolean): List<EnglishLinePlanner.Row> {
        val tokens = atoms.map { atom ->
            val kind = when (atom.kind) {
                EnglishAtomKind.Word -> Kind.WORD
                EnglishAtomKind.Space -> Kind.SPACE
                EnglishAtomKind.SoftHyphen -> Kind.SOFT_HYPHEN
                else -> Kind.FIXED
            }
            EnglishLinePlanner.Token(atom.start, atom.end, atom.width, kind, atom.breakAfter,
                atom.graphemes, meter.hyphen(atom.styleIndex).reservedWidth)
        }
        return EnglishLinePlanner(text, tokens, legal,
            measure = { _, from, to -> meter.advance(from, to) },
            checkpoint = { cancel?.checkpoint() },
            shortBreaks = shortBreaks,
        ).plan(width, indent, continues)
    }

    fun fragments(row: EnglishLinePlanner.Row): List<EnglishAtom> = (row.first..row.last).map { i ->
        val atom = atoms[i]
        val start = maxOf(row.start, atom.start)
        val end = minOf(row.end, atom.end)
        val split = row.hyphenated && i == row.last && atom.kind == EnglishAtomKind.Word
        if (start == atom.start && end == atom.end && !split) return@map atom
        val g = atom.graphemes
        EnglishAtom(start, end, atom.kind, atom.styleIndex, meter.advance(start, end),
            atom.breakAfter, g.copyOfRange(g.binarySearch(start), g.binarySearch(end) + 1),
            autoHyphen = split)
    }
}
