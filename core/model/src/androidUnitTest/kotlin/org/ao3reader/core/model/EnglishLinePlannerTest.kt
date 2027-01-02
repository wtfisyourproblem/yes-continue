package org.ao3reader.core.model

import org.ao3reader.core.model.EnglishLinePlanner.Kind
import org.ao3reader.core.model.EnglishLinePlanner.Token
import org.junit.Assert.*
import org.junit.Test

class EnglishLinePlannerTest {
    // Synthetic advances make the cap, glyph boundaries and hyphen reservation exact.
    private fun layout(
        text: String, width: Float, indent: Float = 0f, continues: Boolean = false,
        legal: Set<Int> = emptySet(), forbidden: Set<Int> = emptySet(), short: Set<Int> = emptySet(),
    ): List<EnglishLinePlanner.Row> {
        val atoms = Regex(" +|[^ ]+").findAll(text).map { match ->
            val start = match.range.first
            val end = match.range.last + 1
            val space = text[start] == ' '
            val advance = if (!space) 5f else if (text.getOrNull(start - 1) == ',') 4f else 2f
            Token(start, end, advance * (end - start), if (space) Kind.SPACE else Kind.WORD, space,
                (start..end).filterNot { it in forbidden }.toIntArray(), 3f)
        }.toList()
        val plan = EnglishLinePlanner(text, atoms, BooleanArray(text.length + 1) { it in legal },
            measure = { _, from, to -> (to - from) * 5f },
            shortBreaks = BooleanArray(text.length + 1) { it in short },
        ).plan(width, indent, continues)
        var pos = 0
        for ((i, row) in plan.withIndex()) {
            assertEquals(pos, row.start)
            assertTrue(row.end > pos)
            assertFalse(row.end in forbidden)
            pos = row.end
            var measured = if (row.hyphenated) 3f else 0f
            for (index in row.first..row.last) {
                val t = atoms[index]
                if (t.start >= row.visibleEnd) break
                val count = minOf(t.end, row.end) - maxOf(t.start, row.start)
                measured += if (t.kind == Kind.SPACE) {
                    val adjusted = row.spaceWidth(t.width, text.getOrNull(t.start - 1) == ',')
                    assertTrue(adjusted <= t.width * 1.8f)
                    assertTrue(adjusted >= t.width * 0.67f)
                    adjusted
                } else count * 5f * row.wordScale
            }
            assertEquals(i < plan.lastIndex || continues, row.justified)
            val target = width - if (i == 0) indent else 0f
            if (row.justified) assertEquals("line $i at $width", target, measured, 0.001f)
            else assertTrue(measured <= target + 0.001f && row.spaceRatio == 1f)
        }
        assertEquals(text.length, pos)
        return plan
    }

    @Test fun ordinaryBreaksWinBeforeArbitraryCuts() {
        val rows = layout("aa bb cccc", 23.6f)
        assertEquals(6, rows.first().end)
        assertFalse(rows.first().hyphenated)
        assertEquals(1.8f, rows.first().spaceRatio, 0.0001f)
        assertTrue(rows.all { it.wordScale == 1f })
    }

    @Test fun dictionaryCutReservesTheHyphen() {
        val rows = layout("aa beautiful", 35f, legal = setOf(7))
        assertEquals(7, rows.first().end)
        assertTrue(rows.first().hyphenated)
        assertEquals(1f, rows.first().wordScale, 0f)
    }

    @Test fun shortDictionaryPointWinsOverAnArbitraryCut() {
        // Four compressible gaps allow either "wa-" or "wat-".
        val row = layout("a b c d water", 44f, short = setOf(10)).first()
        assertEquals(10, row.end)
        assertTrue(row.hyphenated)
        assertEquals(1f, row.wordScale, 0f)
    }

    @Test fun arbitraryCutMayLeaveOnlyOneLetter() {
        val row = layout("aa abc", 20f).first()
        assertEquals(4, row.end)
        assertTrue(row.hyphenated)
        assertEquals(1f, row.wordScale, 0f)
    }

    @Test fun aLongWordCanBreakRepeatedlyButNeverInsideAGrapheme() {
        val rows = layout("ab👩‍💻cdefghijklmnop", 23f, forbidden = (3..6).toSet())
        assertTrue(rows.size >= 4)
        assertTrue(rows.dropLast(1).all { it.hyphenated })
    }

    @Test fun noSpaceLineAndContinuationStillReachTheMargin() {
        val rows = layout("abcdefghijklmn", 24f, continues = true)
        assertTrue(rows.any { it.wordScale != 1f })
    }

    @Test fun punctuationAndDifferentSpaceWidthsStayUnderTheSameCap() {
        val rows = layout("a, bb cc extra", 40.8f)
        assertEquals(9, rows.first().end)
        assertEquals(1.8f, rows.first().markedRatio, 0.0001f)
    }

    @Test fun arbitraryBreaksStayInsideQuotedAndPunctuatedWords() {
        val text = "She said “Wait.” Then, suddenly, he turned."
        for (width in 18..100) {
            for (row in layout(text, width.toFloat())) {
                if (!row.hyphenated) continue
                assertFalse(text[row.end] in ".,”")
                assertNotEquals('“', text[row.end - 1])
            }
        }
    }

    @Test fun aStyleBoundaryInsideAWordCanBeADictionaryCut() {
        val text = "beautiful"
        val tokens = listOf(
            Token(0, 4, 20f, Kind.WORD, false, intArrayOf(0, 1, 2, 3, 4), 3f),
            Token(4, 9, 20f, Kind.WORD, true, intArrayOf(4, 5, 6, 7, 8, 9), 4f),
        )
        val rows = EnglishLinePlanner(text, tokens, BooleanArray(10) { it == 4 },
            measure = { _, _, _ -> error("No arbitrary cuts needed") },
        ).plan(23f, 0f, false)
        assertTrue(rows.first().hyphenated)
        assertEquals(4, rows.first().end)
        assertEquals(4, rows.last().start)
    }

    @Test fun checkNarrowAndWideColumnsWithIndentAndMultipleSpaces() {
        for (width in 25..152) {
            layout("She,  too, had watched extraordinarily long shadows fall on the water.", width.toFloat(), 8f)
        }
    }

    @Test fun budgetFallbackUsesTheSameSpacingPolicy() {
        val rows = layout("xx aaaaaa, ".repeat(1100) + "end", 72f)
        assertTrue(rows.size > 500)
    }
}
