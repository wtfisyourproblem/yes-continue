@file:OptIn(kotlinx.cinterop.BetaInteropApi::class)

package org.ao3reader.platform

import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync
import cnames.structs.__CFLocale
import cnames.structs.__CFString
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import platform.CoreFoundation.CFRangeMake
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringGetHyphenationLocationBeforeIndex
import platform.CoreFoundation.CFStringIsHyphenationAvailableForLocale
import platform.CoreFoundation.CFStringTokenizerAdvanceToNextToken
import platform.CoreFoundation.CFStringTokenizerCreate
import platform.CoreFoundation.CFStringTokenizerGetCurrentTokenRange
import platform.CoreFoundation.kCFNotFound
import platform.CoreFoundation.kCFStringTokenizerTokenNone
import platform.CoreFoundation.kCFStringTokenizerUnitLineBreak
import platform.CoreFoundation.kCFStringTokenizerUnitWordBoundary
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSMakeRange
import platform.Foundation.NSLocale
import platform.Foundation.NSString
import platform.Foundation.NSStringEnumerationByComposedCharacterSequences
import platform.Foundation.NSStringEnumerationSubstringNotRequired
import platform.Foundation.create
import platform.Foundation.enumerateSubstringsInRange
import platform.Foundation.precomposedStringWithCanonicalMapping

@OptIn(ExperimentalForeignApi::class)
internal actual fun graphemeClusterBoundaries(text: String, languageTag: String?): IntArray {
    if (text.isEmpty()) return intArrayOf(0)
    val nsStr = NSString.create(string = text)
    val len = nsStr.length
    if (len == 0uL) return intArrayOf(0)
    val stops = IntArray(text.length + 1)
    var count = 0
    stops[count++] = 0
    nsStr.enumerateSubstringsInRange(
        range = NSMakeRange(0u, len),
        options = NSStringEnumerationByComposedCharacterSequences or NSStringEnumerationSubstringNotRequired,
    ) { _, subRange, _, _ ->
        val end = subRange.useContents { (location + length).toInt() }.coerceIn(0, text.length)
        if (count < stops.size && end > stops[count - 1]) {
            stops[count++] = end
        }
    }
    if (stops[count - 1] < text.length && count < stops.size) {
        stops[count++] = text.length
    }
    return stops.copyOf(count)
}

private class WordTokenBoundaryCache(
    val text: String,
    val localeId: String,
    val pairs: IntArray, // flattened [s0, e0, s1, e1, ...] sorted by start
)

private val wordTokenCacheLock = PlatformLock()
private var lastWordTokenBoundaryCache: WordTokenBoundaryCache? = null

/** Pick a script-aware fallback locale when caller omitted `languageTag`, instead of forcing CJK into "en". */
private fun resolveWordLocaleIdentifier(text: String, languageTag: String?): String {
    languageTag?.takeIf { it.isNotBlank() }?.let { return it }
    var hasHan = false
    for (i in text.indices) {
        val code = text[i].code
        when {
            code in 0x3040..0x30FF -> return "ja" // Hiragana / Katakana
            code in 0xAC00..0xD7A3 || code in 0x1100..0x11FF -> return "ko"
            code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0xF900..0xFAFF -> hasHan = true
        }
    }
    return if (hasHan) "zh-Hans" else "en"
}

@OptIn(ExperimentalForeignApi::class)
private fun tokenizeWordBoundaries(text: String, localeId: String): IntArray? {
    val nsStr = NSString.create(string = text)
    val nsLocale = NSLocale(localeIdentifier = localeId)
    val cfStrRaw = CFBridgingRetain(nsStr)
    val cfLocRaw = CFBridgingRetain(nsLocale)
    try {
        val cfStr = cfStrRaw?.reinterpret<__CFString>() ?: return null
        val cfLoc = cfLocRaw?.reinterpret<__CFLocale>()
        val tokenizer = CFStringTokenizerCreate(
            alloc = null,
            string = cfStr,
            range = CFRangeMake(0L, nsStr.length.toLong()),
            options = kCFStringTokenizerUnitWordBoundary,
            locale = cfLoc,
        ) ?: return null
        try {
            val flat = ArrayList<Int>()
            while (CFStringTokenizerAdvanceToNextToken(tokenizer) != kCFStringTokenizerTokenNone) {
                val range = CFStringTokenizerGetCurrentTokenRange(tokenizer)
                range.useContents {
                    val start = location.toInt()
                    val end = (location + length).toInt()
                    if (start >= 0 && end > start) {
                        flat.add(start)
                        flat.add(end)
                    }
                }
            }
            return IntArray(flat.size) { flat[it] }
        } finally {
            CFRelease(tokenizer)
        }
    } finally {
        if (cfStrRaw != null) CFRelease(cfStrRaw)
        if (cfLocRaw != null) CFRelease(cfLocRaw)
    }
}

/**
 * iOS `CFStringTokenizer` word lookup. Tokenizes a `(text, locale)` pair at most once and caches its
 * boundary table under a small lock so repeated `wordAt` / `wordsIn` lookups are binary searches
 * instead of re-tokenizing from offset 0 on every character (previously O(N²) on long passages).
 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun platformWordBoundaryAt(text: String, index: Int, languageTag: String?): IntArray? {
    if (text.isEmpty() || index !in text.indices) return null
    val localeId = resolveWordLocaleIdentifier(text, languageTag)
    val cached = wordTokenCacheLock.withSync {
        lastWordTokenBoundaryCache?.takeIf { it.text == text && it.localeId == localeId }?.pairs
    }
    val pairs = cached ?: tokenizeWordBoundaries(text, localeId)?.also { fresh ->
        wordTokenCacheLock.withSync {
            lastWordTokenBoundaryCache = WordTokenBoundaryCache(text, localeId, fresh)
        }
    } ?: return null

    var lo = 0
    var hi = (pairs.size / 2) - 1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val start = pairs[mid * 2]
        val end = pairs[mid * 2 + 1]
        when {
            index < start -> hi = mid - 1
            index >= end -> lo = mid + 1
            else -> return intArrayOf(start, end)
        }
    }
    return null
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun lineBreakOpportunities(text: String, languageTag: String?): BooleanArray {
    val breaks = BooleanArray(text.length + 1)
    breaks[0] = true
    if (text.isEmpty()) return breaks
    breaks[text.length] = true

    val nsStr = NSString.create(string = text)
    val nsLocale = NSLocale(localeIdentifier = languageTag?.takeIf { it.isNotBlank() } ?: "en")
    val cfStrRaw = CFBridgingRetain(nsStr)
    val cfLocRaw = CFBridgingRetain(nsLocale)
    try {
        val cfStr = cfStrRaw?.reinterpret<__CFString>() ?: return breaks
        val cfLoc = cfLocRaw?.reinterpret<__CFLocale>()
        val tokenizer = CFStringTokenizerCreate(
            alloc = null,
            string = cfStr,
            range = CFRangeMake(0L, nsStr.length.toLong()),
            options = kCFStringTokenizerUnitLineBreak,
            locale = cfLoc,
        ) ?: return breaks
        try {
            while (CFStringTokenizerAdvanceToNextToken(tokenizer) != kCFStringTokenizerTokenNone) {
                val range = CFStringTokenizerGetCurrentTokenRange(tokenizer)
                range.useContents {
                    val start = location.toInt()
                    val end = (location + length).toInt()
                    if (start in breaks.indices) breaks[start] = true
                    if (end in breaks.indices) breaks[end] = true
                }
            }
        } finally {
            CFRelease(tokenizer)
        }
    } finally {
        if (cfStrRaw != null) CFRelease(cfStrRaw)
        if (cfLocRaw != null) CFRelease(cfLocRaw)
    }
    return breaks
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun lineBreakBoundaries(text: String, languageTag: String?): IntArray {
    if (text.isEmpty()) return intArrayOf(0)
    val stops = BooleanArray(text.length + 1)
    stops[0] = true
    stops[text.length] = true
    val nsStr = NSString.create(string = text)
    val nsLocale = NSLocale(localeIdentifier = languageTag?.takeIf { it.isNotBlank() } ?: "en")
    val cfStrRaw = CFBridgingRetain(nsStr)
    val cfLocRaw = CFBridgingRetain(nsLocale)
    try {
        val cfStr = cfStrRaw?.reinterpret<__CFString>()
        val cfLoc = cfLocRaw?.reinterpret<__CFLocale>()
        if (cfStr != null) {
            val tokenizer = CFStringTokenizerCreate(
                alloc = null,
                string = cfStr,
                range = CFRangeMake(0L, nsStr.length.toLong()),
                options = kCFStringTokenizerUnitLineBreak,
                locale = cfLoc,
            )
            if (tokenizer != null) {
                try {
                    while (CFStringTokenizerAdvanceToNextToken(tokenizer) != kCFStringTokenizerTokenNone) {
                        val range = CFStringTokenizerGetCurrentTokenRange(tokenizer)
                        range.useContents {
                            val start = location.toInt()
                            val end = (location + length).toInt()
                            if (start in stops.indices) stops[start] = true
                            if (end in stops.indices) stops[end] = true
                        }
                    }
                } finally {
                    CFRelease(tokenizer)
                }
            }
        }
    } finally {
        if (cfStrRaw != null) CFRelease(cfStrRaw)
        if (cfLocRaw != null) CFRelease(cfLocRaw)
    }
    var count = 0
    for (b in stops) if (b) count++
    val out = IntArray(count)
    var idx = 0
    for (i in stops.indices) if (stops[i]) out[idx++] = i
    return out
}

internal actual fun normalizeNfc(text: String): String =
    NSString.create(string = text).precomposedStringWithCanonicalMapping

@OptIn(ExperimentalForeignApi::class)
internal actual fun platformSystemHyphenationBreaks(text: String, languageTag: String): BooleanArray? {
    if (text.length < 5 || '\uFFFC' in text) return null
    val nsLocale = NSLocale(localeIdentifier = languageTag.takeIf { it.isNotBlank() } ?: return null)
    val cfLocRaw = CFBridgingRetain(nsLocale) ?: return null
    val nsStr = NSString.create(string = text)
    val cfStrRaw = CFBridgingRetain(nsStr)
    try {
        val cfLoc = cfLocRaw.reinterpret<__CFLocale>()
        if (!CFStringIsHyphenationAvailableForLocale(cfLoc)) return null
        val cfStr = cfStrRaw?.reinterpret<__CFString>() ?: return null
        val out = BooleanArray(text.length + 1)
        var found = false
        var i = 0
        val n = text.length
        while (i < n) {
            while (i < n && !text[i].isLetter()) i++
            val start = i
            while (i < n && text[i].isLetter()) i++
            val end = i
            if (end - start >= 5) {
                val limit = CFRangeMake(start.toLong(), (end - start).toLong())
                var cursor = (end - 1).toLong()
                while (cursor > start + 1) {
                    val at = CFStringGetHyphenationLocationBeforeIndex(
                        string = cfStr,
                        location = cursor,
                        limitRange = limit,
                        options = 0uL,
                        locale = cfLoc,
                        character = null,
                    )
                    if (at == kCFNotFound || at <= start + 1 || at >= end - 1) break
                    val pos = at.toInt()
                    if (pos in (start + 2)..(end - 2)) {
                        out[pos] = true
                        found = true
                    }
                    cursor = at
                }
            }
        }
        return if (found) out else null
    } finally {
        if (cfStrRaw != null) CFRelease(cfStrRaw)
        CFRelease(cfLocRaw)
    }
}
