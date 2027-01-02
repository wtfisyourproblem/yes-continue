package org.ao3reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Latin-script checks for [ReaderWordResolver] (pure string logic, JVM-safe).
 * CJK word segmentation routes to platform `BreakIterator` / `CFStringTokenizer` and is covered on device.
 */
class ReaderWordResolverTest {

    @Test
    fun latinWordWithApostropheAndHyphenStaysWhole() {
        val text = "wasn't well-known today"
        assertEquals(WordSpan(0, 6), ReaderWordResolver.wordAt(text, 2))
        assertEquals(WordSpan(7, 17), ReaderWordResolver.wordAt(text, 10))
        assertEquals(WordSpan(18, 23), ReaderWordResolver.wordAt(text, 18))
    }

    @Test
    fun typographicApostropheAndDiacriticsAreWordChars() {
        val text = "l’amour café"
        // l=0, ’=1, a=2, m=3, o=4, u=5, r=6 -> [0, 7); space at 7; c=8, a=9, f=10, é=11 -> [8, 12)
        assertEquals(WordSpan(0, 7), ReaderWordResolver.wordAt(text, 3))
        assertEquals(WordSpan(8, 12), ReaderWordResolver.wordAt(text, 9))
    }

    @Test
    fun spacesAndStandalonePunctuationReturnNull() {
        val text = "foo — bar"
        assertNull(ReaderWordResolver.wordAt(text, 3))
        assertNull(ReaderWordResolver.wordAt(text, 4))
        assertEquals(WordSpan(6, 9), ReaderWordResolver.wordAt(text, 6))
        assertNull(ReaderWordResolver.wordAt(text, -1))
        assertNull(ReaderWordResolver.wordAt("", 0))
        assertNull(ReaderWordResolver.wordAt(text, 99))
    }

    @Test
    fun outOfRangeTouchOnLatinCoreStillResolvesWord() {
        val text = "hello world"
        assertEquals(WordSpan(0, 5), ReaderWordResolver.wordAt(text, 4))
        assertEquals(WordSpan(6, 11), ReaderWordResolver.wordAt(text, 6))
    }

    @Test
    fun wordsInDeduplicatesAndRespectsLimit() {
        val text = "alpha beta alpha gamma beta delta"
        assertEquals(listOf("alpha", "beta", "gamma"), ReaderWordResolver.wordsIn(text, 0, text.length, limit = 3))
        assertEquals(listOf("alpha", "beta"), ReaderWordResolver.wordsIn(text, 0, text.length, limit = 2))
        // Default limit is MAX_CANDIDATES (20), so all 4 distinct words are returned in order.
        assertEquals(listOf("alpha", "beta", "gamma", "delta"), ReaderWordResolver.wordsIn(text, 0, text.length))
    }

    @Test
    fun surroundingContextDoesNotSplitSurrogatePair() {
        // Emoji surrogate pair at indices 20 (high) and 21 (low).
        val text = "p".repeat(20) + "\uD83D\uDE00" + "q".repeat(25)
        // Select [0, 3): left = 0, right = 3 + 18 = 21 -> lands exactly on the low surrogate,
        // matching Android `right + 1` (context ends after the full emoji, never mid-pair).
        val (before1, after1) = ReaderWordResolver.surroundingContext(text, 0, 3)
        assertEquals("", before1)
        assertEquals("p".repeat(17) + "\uD83D\uDE00", after1)

        // Select [39, 40): left = 39 - 18 = 21 -> low surrogate on the left edge, must step back to 20
        // so `before` starts with the full surrogate pair.
        val (before2, _) = ReaderWordResolver.surroundingContext(text, 39, 40)
        assertEquals("\uD83D\uDE00" + "q".repeat(17), before2)
    }

    @Test
    fun nonLatinPunctuationAndEmojiReturnNullBeforePlatformSegmenter() {
        // Non-word punctuation is rejected by `isWordCore` before calling android.icu (a JVM stub
        // in local unit tests without Robolectric). CJK segmentation itself must be checked on device.
        assertNull(ReaderWordResolver.wordAt("，。", 0, "zh-CN"))

        // Emoji surrogate halves are not word-core chars; never split or return a partial surrogate.
        val emojiText = "\uD83D\uDE00"
        assertNull(ReaderWordResolver.wordAt(emojiText, 0, "en"))
        assertNull(ReaderWordResolver.wordAt(emojiText, 1, "en"))
    }

    @Test
    fun combiningMarksAttachToBaseWord() {
        // Combining acute accent U+0301 is a NON_SPACING_MARK and must extend `isWordCore`.
        val text = "cafe\u0301"
        assertEquals(WordSpan(0, 5), ReaderWordResolver.wordAt(text, 4))
    }
}
