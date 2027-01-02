package org.ao3reader.core.model

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.text.Normalizer

class PunctuationAndHyphenationTest {

    @Test
    fun punctuationMetricsOpenCloseAndCenteredMatchAndroidFormula() {
        val fontPx = 20f
        val safety = inkPadding(fontPx) // 1 + 20 * 0.02 / 2 = 1.2f
        assertEquals(1.2f, safety, 0.0001f)

        // Closing comma: ink sits on left [2..8] inside 20px em box.
        val comma = PunctuationMetrics.measure('，', 20f, fontPx, 2f, 8f, boundsEmpty = false)
        assertEquals(0f, comma.leading, 0.0001f)
        assertTrue(comma.trailing > 0f)
        assertEquals(8f + safety - 20f, comma.edgeDelta, 0.0001f)
        assertEquals(1.0f, comma.expansion, 0.0001f)

        // Opening quote: ink sits on right [12..18] inside 20px em box.
        val openQuote = PunctuationMetrics.measure('“', 20f, fontPx, 12f, 18f, boundsEmpty = false)
        assertTrue(openQuote.leading > 0f)
        assertEquals(0f, openQuote.trailing, 0.0001f)
        assertTrue(openQuote.edgeDelta >= 0f)

        // Centered colon: both leading and trailing shrink within budget (width - 0.55 * em = 9px).
        val colon = PunctuationMetrics.measure('：', 20f, fontPx, 8f, 12f, boundsEmpty = false)
        assertTrue(colon.leading > 0f)
        assertTrue(colon.trailing > 0f)
        assertTrue(colon.leading + colon.trailing <= 9f + 0.001f)

        // Empty bounds returns NONE.
        assertSame(
            PunctuationMetrics.NONE,
            PunctuationMetrics.measure('。', 20f, fontPx, 0f, 0f, boundsEmpty = true),
        )
    }

    @Test
    fun punctuationMetricsMultilingualCapsJapaneseAndWestern() {
        val fontPx = 20f
        val jaPeriod = PunctuationMetrics.measureMultilingual(
            char = '。',
            width = 20f,
            fontPx = fontPx,
            boundsLeft = 1f,
            boundsRight = 6f,
            boundsEmpty = false,
            isOpen = false,
            isClose = true,
            japanese = true,
        )
        assertEquals(0f, jaPeriod.leading, 0.0001f)
        assertEquals(10f, jaPeriod.trailing, 0.0001f) // min(20-6-1.2, 20*0.5) = 10

        val frQuote = PunctuationMetrics.measureMultilingual(
            char = '«',
            width = 10f,
            fontPx = fontPx,
            boundsLeft = 4f,
            boundsRight = 9f,
            boundsEmpty = false,
            isOpen = true,
            isClose = false,
            japanese = false,
        )
        assertEquals(1.8f, frQuote.leading, 0.0001f) // min(4-1.2=2.8, 10*0.18=1.8)
        assertEquals(0f, frQuote.trailing, 0.0001f)
    }

    @Test
    fun punctuationCompressionCascadeMatchesAndroid() {
        val squeezeAdj = PunctuationCompression.Adjustment(
            room = -10f,
            paired = 6f,
            single = 8f,
            cross = 0f,
            crossExtra = 0f,
            spaces = 0f,
            punctuation = 0f,
            hanCount = 5,
            otherCount = 0,
            last = false,
        )
        assertEquals(10f, squeezeAdj.squeeze, 0.0001f)
        assertEquals(1f, squeezeAdj.pairRatio, 0.0001f)
        assertEquals(0.5f, squeezeAdj.singleRatio, 0.0001f)

        val expandAdj = PunctuationCompression.Adjustment(
            room = 10f,
            paired = 0f,
            single = 0f,
            cross = 2f,
            crossExtra = 1f,
            spaces = 2f,
            punctuation = 1f,
            hanCount = 4,
            otherCount = 0,
            last = false,
        )
        assertEquals(1f, expandAdj.crossRatio, 0.0001f)
        assertEquals(1f, expandAdj.crossExtraRatio, 0.0001f)
        assertEquals(1f, expandAdj.spaceRatio, 0.0001f)
        assertEquals(1f, expandAdj.punctuationRatio, 0.0001f)
        assertEquals(4f, expandAdj.residual, 0.0001f)
        assertEquals(1f, expandAdj.tracking, 0.0001f)
        assertFalse(expandAdj.useOther)
    }

    @Test
    fun sharedLiangHyphenatorMatchesEnglishDictionaryAndRules() {
        val datFile = listOf(
            File("../../app/src/main/resources/hyphenation/en.dat"),
            File("../app/src/main/resources/hyphenation/en.dat"),
            File("app/src/main/resources/hyphenation/en.dat"),
        ).firstOrNull { it.exists() }
        assertNotNull("en.dat should be present in app/src/main/resources/hyphenation/", datFile)
        val engine = LiangPatternHyphenator.parse(datFile!!.readBytes())
        assertNotNull(engine)

        val text = "A wonderful https://example.org/beautiful test@domain.com water"
        val out = BooleanArray(text.length + 1)
        val shortWords = BooleanArray(text.length + 1)
        val ok = HyphenationCollector.collect(
            language = "en",
            text = text,
            out = out,
            shortWords = shortWords,
            patternProvider = { if (it == "en") engine else null },
            normalizeNfc = { Normalizer.normalize(it, Normalizer.Form.NFC) },
            isExpectedScript = { c, _ -> c in 'a'..'z' },
            isWordChar = { it.isLetter() },
            isCombiningMark = { Character.getType(it) == Character.NON_SPACING_MARK.toInt() },
        )
        assertTrue(ok)
        // "wonderful" gets hyphenation points in out.
        val wStart = text.indexOf("wonderful")
        assertTrue((wStart + 2 until wStart + "wonderful".length - 1).any { out[it] })
        // Protected URL and email must NOT get hyphenation points.
        val urlStart = text.indexOf("https://")
        val urlEnd = text.indexOf(' ', urlStart)
        assertFalse((urlStart..urlEnd).any { out[it] || shortWords[it] })
        val mailStart = text.indexOf("test@")
        val mailEnd = text.indexOf(' ', mailStart)
        assertFalse((mailStart..mailEnd).any { out[it] || shortWords[it] })
        // 5-letter word "water" goes to shortWords, not out.
        val shortStart = text.indexOf("water")
        assertFalse((shortStart..shortStart + 5).any { out[it] })
    }

    @Test
    fun indonesianHyphenationAndTurkishLowercasingWork() {
        // "makan" ends with "-an", so EYD V rule intentionally skips breaking before "kan".
        assertFalse(HyphenationCollector.indonesianBreaks("makan").contains(2))
        // "membaca" breaks cleanly between syllables.
        val breaks = HyphenationCollector.indonesianBreaks("membaca")
        assertTrue(breaks.contains(3))
        assertTrue(breaks.contains(5))
        assertEquals("ışık", HyphenationCollector.lowercaseForLanguage("IŞIK", "tr"))
        assertEquals("istanbul", HyphenationCollector.lowercaseForLanguage("İSTANBUL", "tr"))
    }

    @Test
    fun ideographicCodePointCoversSupplementaryCjkExtensionB() {
        val extB = "\uD840\uDC00" // U+20000
        val cp = codePointAtUtf16(extB, 0)
        assertEquals(0x20000, cp)
        assertEquals(2, charCountUtf16(cp))
        assertTrue(isIdeographicCodePoint(cp))
        assertTrue(isIdeographicCodePoint('中'.code))
        assertFalse(isIdeographicCodePoint('A'.code))
    }
}
