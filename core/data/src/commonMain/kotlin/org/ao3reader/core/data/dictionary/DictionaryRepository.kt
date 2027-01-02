package org.ao3reader.core.data.dictionary

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync

class DictionaryRepository internal constructor(
    private val find: (String) -> List<DictionaryHit>,
    private val prepareStore: () -> Unit = {},
) {
    private constructor(store: BundledDictionary) : this(store::find, store::prepare)
    constructor(context: PlatformContext) : this(BundledDictionary(context))

    private val lock = PlatformLock()
    private val cache = LinkedHashMap<String, DictionaryResult>(64)

    /** 首次进入阅读器时后台预热。失败时保留查词时从包内重试的机会。 */
    suspend fun prepare() = withContext(Dispatchers.IO) {
        try {
            prepareStore()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
    }

    suspend fun lookup(rawWord: String): DictionaryResult = withContext(Dispatchers.IO) {
        val key = rawWord.trim { !it.isLetterOrDigit() }
            .replace('’', '\'').replace('‘', '\'').replace('‐', '-').replace('‑', '-')
        if (key.none(Char::isLetter) || key.any { it.isWhitespace() || (it.isLetter() && !it.isLatin()) }) {
            return@withContext DictionaryResult.NotFound
        }

        lock.withSync { cache[key] }?.let { return@withContext it }
        try {
            var entries = matchingEntries(key)
            if (entries.isEmpty() && key.endsWith("'s", ignoreCase = true) && key.length > 2) {
                entries = matchingEntries(key.dropLast(2))
            }
            val result = if (entries.isEmpty()) DictionaryResult.NotFound else DictionaryResult.Success(entries)
            lock.withSync {
                if (cache.size >= 64) cache.remove(cache.keys.first())
                cache[key] = result
            }
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            DictionaryResult.Unavailable
        }
    }

    private fun matchingEntries(key: String): List<DictionaryEntry> {
        val original = find(key)
        val lower = key.lowercase()
        if (lower == key || original.any { !it.alias }) return selectEntries(key, original)
        val lowercaseHits = find(lower)
        if (lowercaseHits.any { !it.alias }) return selectEntries(lower, lowercaseHits)
        return selectEntries(key, original).ifEmpty { selectEntries(lower, lowercaseHits) }
    }
}

private fun Char.isLatin(): Boolean =
    code in 0x0041..0x005A || code in 0x0061..0x007A ||
        code in 0x00C0..0x024F || code in 0x1E00..0x1EFF

private fun selectEntries(key: String, hits: List<DictionaryHit>): List<DictionaryEntry> {
    val direct = hits.filterNot { it.alias }.map { it.entry }
    val aliases = hits.filter { it.alias && it.entry.headword.none(Char::isWhitespace) }.map { it.entry }
    if (aliases.isEmpty()) return direct
    val word = key.lowercase()
    val stems = when {
        word.endsWith("ing") -> verbStems(word.dropLast(3))
        word.endsWith("ied") || word.endsWith("ies") -> listOf(word.dropLast(1), word.dropLast(3) + "y")
        word.endsWith("ed") -> verbStems(word.dropLast(2))
        word.endsWith("s") && word.length > 3 -> listOf(word.dropLast(1), word.removeSuffix("es"))
        else -> emptyList()
    }
    val irregular = irregularCandidates[word].orEmpty().mapNotNull { stem ->
        aliases.firstOrNull { it.headword.equals(stem, true) }
    }
    val regular = stems.firstNotNullOfOrNull { stem -> aliases.firstOrNull { it.headword.equals(stem, true) } }
    val related = when {
        irregular.isNotEmpty() -> irregular
        regular != null -> listOf(regular)
        direct.isEmpty() && word.length > 2 && aliases.size == 1 && aliases.single().headword.length > 1 -> aliases
        else -> emptyList()
    }
    return (direct + related).distinctBy { it.headword }
}

private fun verbStems(stem: String): List<String> = buildList {
    if (stem.length >= 3 && stem.last() == stem[stem.length - 2]) add(stem.dropLast(1))
    add(stem + "e")
    add(stem)
}

private val irregularCandidates = mapOf(
    "is" to listOf("be"), "was" to listOf("be"), "were" to listOf("be"), "been" to listOf("be"),
    "am" to listOf("be"), "are" to listOf("be"), "sat" to listOf("sit"), "saw" to listOf("see"),
    "felt" to listOf("feel"), "gone" to listOf("go"), "went" to listOf("go"), "held" to listOf("hold"),
    "left" to listOf("leave"), "drew" to listOf("draw"), "caught" to listOf("catch"), "lay" to listOf("lie"),
    "fell" to listOf("fall"), "torn" to listOf("tear"), "thought" to listOf("think"), "broke" to listOf("break"),
    "spoken" to listOf("speak"), "broken" to listOf("break"), "lost" to listOf("lose"), "found" to listOf("find"),
    "got" to listOf("get"), "rode" to listOf("ride"), "done" to listOf("do"), "men" to listOf("man"),
    "teeth" to listOf("tooth"), "better" to listOf("good", "well"), "best" to listOf("good", "well"),
    "did" to listOf("do"), "does" to listOf("do", "doe"), "has" to listOf("have"), "came" to listOf("come"),
    "made" to listOf("make"), "met" to listOf("meet"), "said" to listOf("say"), "heard" to listOf("hear"),
    "given" to listOf("give"), "written" to listOf("write"), "drunk" to listOf("drink"), "ate" to listOf("eat"),
    "spoke" to listOf("speak"), "kept" to listOf("keep"), "sent" to listOf("send"), "built" to listOf("build"),
    "led" to listOf("lead"), "lit" to listOf("light"), "woke" to listOf("wake"), "worn" to listOf("wear"),
    "fallen" to listOf("fall"), "grew" to listOf("grow"), "grown" to listOf("grow"), "chosen" to listOf("choose"),
    "drove" to listOf("drive"), "laid" to listOf("lay"), "forgotten" to listOf("forget"), "lying" to listOf("lie"),
    "dying" to listOf("die"), "leaves" to listOf("leave", "leaf"),
)
