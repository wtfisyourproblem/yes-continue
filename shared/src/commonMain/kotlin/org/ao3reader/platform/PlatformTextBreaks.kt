package org.ao3reader.platform

/**
 * Returns sorted UTF-16 grapheme cluster boundary offsets `[0, ..., text.length]` using the
 * platform's native ICU UAX #29 implementation (`BreakIterator.getCharacterInstance` on Android,
 * `NSStringEnumerationByComposedCharacterSequences` on iOS).
 */
internal expect fun graphemeClusterBoundaries(text: String, languageTag: String?): IntArray

/**
 * Platform word segmentation for non-Latin scripts: returns the `[start, end)` UTF-16 range of
 * the word containing [index] (`BreakIterator.getWordInstance` on Android, `CFStringTokenizer`
 * unit word boundary on iOS), or `null` when no word covers that offset.
 */
internal expect fun platformWordBoundaryAt(text: String, index: Int, languageTag: String?): IntArray?

/**
 * Returns a `BooleanArray(text.length + 1)` marking legal UAX #14 line-break opportunities
 * (`BreakIterator.getLineInstance` on Android, `CFStringTokenizer` `kCFStringTokenizerUnitLineBreak`
 * on iOS) for multilingual layout.
 */
internal expect fun lineBreakOpportunities(text: String, languageTag: String?): BooleanArray

/**
 * Returns sorted unique UTF-16 line-break boundary offsets `[0, ..., text.length]`
 * matching Android `EnglishTokenizer.boundaries(..., line = true)`.
 */
internal expect fun lineBreakBoundaries(text: String, languageTag: String?): IntArray

/**
 * Canonical Unicode NFC normalization (`Normalizer.Form.NFC` on Android,
 * `NSString.precomposedStringWithCanonicalMapping` on iOS).
 */
internal expect fun normalizeNfc(text: String): String

/**
 * Platform-native system hyphenation fallback for languages not covered by the 12 bundled
 * Liang `.dat` tables (`MeasuredText`+`LineBreaker` on Android API 29+, CoreFoundation
 * `CFStringGetHyphenationLocationBeforeIndex` on iOS). Returns `null` if unavailable.
 */
internal expect fun platformSystemHyphenationBreaks(text: String, languageTag: String): BooleanArray?
