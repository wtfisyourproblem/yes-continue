package org.ao3reader.core.data.repository

import org.ao3reader.core.data.db.TasteLibraryFingerprint
import org.ao3reader.core.data.db.TasteSearchFingerprint
import org.ao3reader.core.model.TasteProfile

internal const val TASTE_PROFILE_TTL_MS = 6 * 60 * 60 * 1000L

internal const val TASTE_PROFILE_WEIGHT_LIMIT = 30

internal data class TasteProfileCache(
    val fingerprint: String,
    val builtAt: Long,
    val profile: TasteProfile,
)

internal fun shouldReuseTasteProfile(cache: TasteProfileCache, fingerprint: String, now: Long): Boolean {
    if (cache.fingerprint != fingerprint) return false
    val age = now - cache.builtAt
    return age >= 0L && age < TASTE_PROFILE_TTL_MS
}

internal fun tasteFingerprint(
    library: TasteLibraryFingerprint,
    searches: TasteSearchFingerprint,
): String = buildString {
    append(library.workCount).append('|')
    append(library.idSum).append('|')
    append(library.kudosIdSum).append('|')
    append(library.laterIdSum).append('|')
    append(library.readIdSum).append('|')
    append(library.finishedIdSum).append('|')
    append(searches.searchCount).append('|')
    append(searches.searchMaxId)
}

internal fun TasteProfile.trimmedForCache(limit: Int = TASTE_PROFILE_WEIGHT_LIMIT): TasteProfile {
    if (weights.size <= limit) return this
    val kept = weights.entries
        .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
        .take(limit)
        .associate { it.key to it.value }
    return copy(weights = kept)
}
